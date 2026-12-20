"""Host tests for the exact SQLite statements used by Replay personal state."""
import pathlib, sqlite3, re, unittest

ROOT=pathlib.Path(__file__).resolve().parents[1]/'app/src/main/java/replay/app'
PERSONAL=(ROOT/'PersonalStore.kt').read_text(encoding='utf-8')
LIBRARY=(ROOT/'Library.kt').read_text(encoding='utf-8')
SYNC=(ROOT/'PersonalSync.kt').read_text(encoding='utf-8')
def sql(source, prefix):
    return re.search(r'db\.execSQL\("('+re.escape(prefix)+r'[^"]+)"',source).group(1)

class PersonalStoreTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        self.db.execute(sql(PERSONAL,'CREATE TABLE records'))
        self.insert=sql(PERSONAL,'INSERT OR IGNORE INTO records')
        self.update=sql(PERSONAL,'UPDATE records SET updated=')
    def merge(self,a,k,t,d,v):
        self.db.execute(self.insert,(a,k,t,d,v))
        self.db.execute(self.update,(t,d,v,a,k,t,t,d))
    def test_merge_idempotent_for_play(self):
        for _ in range(3):self.merge(1,'play:unique',100,'a','{"listened":10000}')
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM records WHERE k LIKE 'play:%'").fetchone()[0],1)
        self.merge(1,'play:unique',200,'a','{"listened":25000}')
        self.merge(1,'play:unique',100,'b','{"listened":10000}')
        self.assertEqual(self.db.execute('SELECT value FROM records').fetchone()[0],'{"listened":25000}')
    def test_deterministic_tie_and_independent_changes(self):
        for a,b in [('a','b'),('b','a')]:
            self.db.execute('DELETE FROM records')
            self.merge(1,'favorite:1/2/3',100,a,a)
            self.merge(1,'favorite:1/2/3',100,b,b)
            self.merge(1,'favorite:1/2/4',101,'x','x')
            self.assertEqual(self.db.execute('SELECT value FROM records ORDER BY k').fetchall(),[('b',),('x',)])
    def test_tombstones_and_account_isolation(self):
        self.merge(1,'playlist:id',100,'a','{"deleted":false}')
        self.merge(2,'playlist:id',100,'b','{"deleted":false}')
        self.merge(1,'playlist:id',200,'a','{"deleted":true}')
        self.merge(1,'playlist:id',100,'b','{"deleted":false}')
        self.assertEqual(self.db.execute('SELECT account,value FROM records ORDER BY account').fetchall(),[(1,'{"deleted":true}'),(2,'{"deleted":false}')])
    def test_genre_upgrade_keeps_existing_tracks(self):
        create=sql(LIBRARY,'CREATE TABLE tracks')
        v1=create.replace(", genre TEXT DEFAULT ''","")
        self.db.execute(v1)
        self.db.execute("INSERT INTO tracks(account,chat,message,title,lyrics) VALUES(1,2,3,'Song','embedded')")
        self.db.execute(sql(LIBRARY,'ALTER TABLE tracks ADD COLUMN genre'))
        self.assertEqual(self.db.execute('SELECT account,chat,message,title,lyrics,genre FROM tracks').fetchone(),(1,2,3,'Song','embedded',''))
    def test_incremental_migration_and_ack(self):
        for table in ('sync_outbox','sync_seen','sync_seed'):
            self.db.execute(sql(PERSONAL,'CREATE TABLE '+table))
        def statement(prefix):
            return re.search(r'd\.execSQL\("('+re.escape(prefix)+r'[^"]+)"',PERSONAL).group(1)
        self.merge(1,'play:unique',100,'a','first')
        self.merge(2,'play:other',100,'b','other')
        self.db.execute(statement('INSERT OR IGNORE INTO sync_outbox SELECT'),(1,))
        self.assertEqual(self.db.execute('SELECT account,k,updated FROM sync_outbox').fetchall(),[(1,'play:unique',100)])
        self.db.execute(statement('INSERT OR REPLACE INTO sync_outbox'),(1,'play:unique',200,'a','new'))
        ack=statement('DELETE FROM sync_outbox WHERE account=? AND k=? AND updated=')
        self.db.execute(ack,(1,'play:unique',100,'a'))
        self.assertEqual(self.db.execute('SELECT updated,value FROM sync_outbox').fetchall(),[(200,'new')])
        self.db.execute(ack,(1,'play:unique',200,'a'))
        self.assertEqual(self.db.execute('SELECT count(*) FROM sync_outbox').fetchone()[0],0)
        seen=statement('INSERT OR IGNORE INTO sync_seen')
        self.db.execute(seen,(1,'v2:hash'));self.db.execute(seen,(1,'v2:hash'))
        self.assertEqual(self.db.execute('SELECT account,token FROM sync_seen').fetchall(),[(1,'v2:hash')])
    def test_checkpoint_restores_merged_history_and_tombstones(self):
        self.merge(1,'play:unique',100,'a','{"listened":10000}')
        self.merge(1,'play:unique',200,'a','{"listened":25000}')
        self.merge(1,'play:other',120,'b','{"listened":5000}')
        self.merge(1,'playlist:id',100,'a','{"deleted":false}')
        self.merge(1,'playlist:id',200,'b','{"deleted":true}')
        self.merge(1,'favorite:1/2/3',100,'a','{"on":true}')
        self.merge(2,'play:private',100,'a','{}')
        snapshot=self.db.execute('SELECT k,updated,device,value FROM records WHERE account=1 ORDER BY k').fetchall()
        self.db.execute('DELETE FROM records')
        # A new device with an offline change and an older surviving backup.
        self.merge(1,'favorite:1/2/3',300,'c','{"on":false}')
        self.merge(1,'playlist:id',100,'a','{"deleted":false}')
        for k,t,d,v in snapshot:
            self.merge(1,k,t,d,v)
        for k,t,d,v in snapshot:
            self.merge(1,k,t,d,v)
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM records WHERE k LIKE 'play:%'").fetchone()[0],2)
        self.assertEqual(self.db.execute("SELECT value FROM records WHERE k='playlist:id'").fetchone()[0],'{"deleted":true}')
        self.assertEqual(self.db.execute("SELECT value FROM records WHERE k='favorite:1/2/3'").fetchone()[0],'{"on":false}')
        self.assertEqual(self.db.execute("SELECT value FROM records WHERE k='play:unique'").fetchone()[0],'{"listened":25000}')
        self.assertEqual(self.db.execute('SELECT COUNT(*) FROM records WHERE account=2').fetchone()[0],0)
    def test_eq_profile_definitions_merge_without_local_effects(self):
        import hashlib, json
        key='eqprofile:'+hashlib.sha256('Headphones'.encode()).hexdigest()
        other='eqprofile:'+hashlib.sha256('Speakers'.encode()).hexdigest()
        self.merge(1,key,100,'a',json.dumps({'name':'Headphones','text':'Preamp: -3 dB'}))
        self.merge(2,key,150,'b',json.dumps({'name':'Headphones','text':'Preamp: -2 dB'}))
        self.merge(1,other,110,'b',json.dumps({'name':'Speakers','text':''}))
        self.merge(1,key,200,'b',json.dumps({'name':'Headphones','text':'Preamp: -5 dB'}))
        self.merge(1,key,100,'a',json.dumps({'name':'Headphones','text':'Preamp: -3 dB'}))
        rows=self.db.execute("SELECT value FROM records WHERE account=1 AND k LIKE 'eqprofile:%'").fetchall()
        self.assertEqual({json.loads(v)['name']:json.loads(v)['text'] for (v,) in rows},{'Headphones':'Preamp: -5 dB','Speakers':''})
        self.assertEqual(json.loads(self.db.execute("SELECT value FROM records WHERE account=2 AND k=?",(key,)).fetchone()[0])['text'],'Preamp: -2 dB')
        self.assertNotIn('Option("playback","eqEnabled"',SYNC)
        self.assertNotIn('Option("playback","protectClipping"',SYNC)
        self.assertNotIn('Option("playback","audioBalance"',SYNC)
        self.assertNotIn('Option("playback","audioCompression"',SYNC)
    def test_snapshot_option_allowlist(self):
        allowed=set(re.findall(r'Option\("([^"]+)","([^"]+)"',SYNC))
        self.assertEqual(allowed,{('session','uiTheme'),('session','uiDynamic'),('playback','complete'),('playback','eventWait'),('playback','qualityMode'),('playback','gainMode'),('playback','musicSpeed'),('playback','podcastSpeed'),('playback','musicSilence'),('playback','podcastSilence'),('playback','seekBack'),('playback','seekForward'),('playback','smartShuffle'),('playback','fadePause'),('playback','prefetch'),('playback','cacheMiB'),('playback','shuffle'),('playback','repeat'),('playback','songSort'),('playback','lyricsMode'),('playback','lyricsLyrically'),('updates','automatic'),('updates','stable'),('diagnostics','enabled')})
        for secret in ['apiId','apiHash','dbKey','databaseEncryptionKey']:
            self.assertNotIn(secret,SYNC)
if __name__=='__main__':unittest.main()
