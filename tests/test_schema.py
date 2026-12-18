"""Host-side validation of SQL used in Library.kt; not an Android test."""
import pathlib, sqlite3, re, unittest
SOURCE=(pathlib.Path(__file__).resolve().parents[1]/'app/src/main/java/replay/app/Library.kt').read_text(encoding='utf-8')
SQL=re.findall(r'db\.execSQL\("(CREATE [^"]+)"\)', SOURCE)
class SchemaTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        for statement in SQL: self.db.execute(statement)
    def insert(self, account, chat, message, topic=1):
        self.db.execute('INSERT INTO tracks(account,chat,message,topic,playlist,title,artist,album,name,duration,mime,size,fileId,uniqueId) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)',(account,chat,message,topic,'Playlist','100% Test','Artist','Album','test.flac',240,'audio/flac',1000,1,'file'))
    def test_browse_excludes_unselected_and_other_accounts(self):
        self.db.execute("INSERT INTO sources(account,chat,name) VALUES(1,2,'Music'),(2,4,'Other')")
        self.insert(1,2,11); self.insert(1,4,12); self.insert(2,4,13)
        # Exact guarded SELECT prefix shared by library and car browsing.
        sql=re.search(r'SELECT \* FROM tracks WHERE account=\? AND EXISTS \(SELECT 1 FROM sources s WHERE s.account=tracks.account AND s.chat=tracks.chat\)', SOURCE).group()
        self.assertEqual([(r[1],r[2]) for r in self.db.execute(sql,(1,))],[(2,11)])
        self.db.execute("DELETE FROM sources WHERE account=1 AND chat=2")
        self.assertEqual(self.db.execute(sql,(1,)).fetchall(),[])
    def test_guarded_insert_after_source_removal(self):
        sql=re.search(r'INSERT OR IGNORE INTO tracks\(account,chat,message,topic,playlist,title,artist,album,name,duration,mime,size,fileId,uniqueId\) SELECT [^"]+',SOURCE).group()
        values=(1,2,3,1,'Topic','Song','Artist','Album','song.flac',120,'audio/flac',1000,1,'unique',1,2)
        self.db.execute(sql,values)
        self.assertEqual(self.db.execute('SELECT count(*) FROM tracks').fetchone()[0],0)
        self.db.execute("INSERT INTO sources(account,chat,name) VALUES(1,2,'Music')")
        self.db.execute(sql,values)
        self.assertEqual(self.db.execute('SELECT count(*) FROM tracks').fetchone()[0],1)
        self.db.execute("DELETE FROM tracks")
        self.db.execute("DELETE FROM sources")
        self.db.execute(sql,values)
        self.assertEqual(self.db.execute('SELECT count(*) FROM tracks').fetchone()[0],0)
    def test_scoped_ids(self):
        self.insert(1,2,3);self.insert(1,4,3);self.insert(2,2,3)
        self.assertEqual(self.db.execute('SELECT count(*) FROM tracks WHERE account=?',(1,)).fetchone()[0],2)
        with self.assertRaises(sqlite3.IntegrityError): self.insert(1,2,3)
    def test_checkpoint_transaction(self):
        self.db.execute('INSERT INTO sources(account,chat,name) VALUES(?,?,?)',(1,2,'Source'))
        self.db.commit()
        self.db.execute('BEGIN');self.insert(1,2,3);self.db.execute('UPDATE sources SET cursor=?,high=? WHERE account=? AND chat=?',(3,5,1,2));self.db.rollback()
        self.assertEqual(self.db.execute('SELECT checkpoint,cursor,high FROM sources').fetchone(),(0,0,0))
        self.assertEqual(self.db.execute('SELECT count(*) FROM tracks').fetchone()[0],0)
    def test_verification_preserves_library_and_audio_cache(self):
        self.db.execute('INSERT INTO sources(account,chat,name,checkpoint,cursor,high) VALUES(?,?,?,?,?,?)',(1,2,'Source',10,7,12))
        self.db.execute('INSERT INTO sources(account,chat,name,checkpoint,cursor,high) VALUES(?,?,?,?,?,?)',(2,2,'Other',20,8,21))
        self.insert(1,2,3)
        self.db.execute('INSERT INTO cache VALUES(?,?,?,?)',(1,23,'one',1))
        self.db.execute('UPDATE sources SET checkpoint=0,cursor=0,high=0 WHERE account=?',(1,))
        self.assertEqual(self.db.execute('SELECT checkpoint,cursor,high FROM sources WHERE account=1').fetchone(),(0,0,0))
        self.assertEqual(self.db.execute('SELECT checkpoint,cursor,high FROM sources WHERE account=2').fetchone(),(20,8,21))
        self.assertEqual(self.db.execute('SELECT count(*) FROM tracks').fetchone()[0],1)
        self.assertEqual(self.db.execute('SELECT count(*) FROM cache').fetchone()[0],1)
    def test_literal_search(self):
        self.insert(1,2,3)
        self.assertEqual(self.db.execute("SELECT count(*) FROM tracks WHERE title LIKE ? ESCAPE '\\'",('%100\\%%',)).fetchone()[0],1)
    def test_cache_scoping(self):
        self.db.execute('INSERT INTO cache VALUES(?,?,?,?)',(1,23,'one',1));self.db.execute('INSERT INTO cache VALUES(?,?,?,?)',(2,23,'two',2))
        self.assertEqual(self.db.execute('SELECT uniqueId FROM cache WHERE account=? AND fileId=?',(1,23)).fetchone()[0],'one')
    def test_audio_cache_cleanup_preserves_index_and_unverified_rows(self):
        self.db.execute('INSERT INTO sources(account,chat,name,checkpoint,cursor,high) VALUES(?,?,?,?,?,?)',(1,2,'Source',10,7,12))
        self.insert(1,2,3)
        self.db.executemany('INSERT INTO cache VALUES(?,?,?,?)',[(1,23,'deleted',1),(1,24,'unverified',2),(2,23,'other-account',3)])
        # Downloads.clearTracked uncaches only a verified file from the current account.
        self.db.execute('DELETE FROM cache WHERE account=? AND fileId=?',(1,23))
        self.assertEqual(self.db.execute('SELECT account,fileId,uniqueId FROM cache ORDER BY account,fileId').fetchall(),[(1,24,'unverified'),(2,23,'other-account')])
        self.assertEqual(self.db.execute('SELECT checkpoint,cursor,high FROM sources WHERE account=1').fetchone(),(10,7,12))
        self.assertEqual(self.db.execute('SELECT title,artist,album FROM tracks').fetchone(),('100% Test','Artist','Album'))
if __name__=='__main__':unittest.main()
