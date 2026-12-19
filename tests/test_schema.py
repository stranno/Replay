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
    def test_raw_source_tags_and_metadata_reset_isolation(self):
        for account in (1,2):
            self.db.execute("INSERT INTO sources(account,chat,name) VALUES(?,2,'Music')",(account,))
            self.insert(account,2,3)
            self.db.execute("INSERT INTO cache VALUES(?,?,?,?)",(account,1,'file',1))
            self.db.execute("INSERT INTO metadata_status VALUES(?,?,?,?,?,?)",(account,2,3,'file','READY',0))
        sql=re.search(r'INSERT OR REPLACE INTO source_tags SELECT[^"]+',SOURCE).group()
        self.db.execute(sql,('Original','Author',239,1,2,3,'file'))
        self.db.execute(sql,('Wrong','Wrong',1,1,2,3,'different'))
        self.assertEqual(self.db.execute("SELECT title,artist,duration FROM source_tags WHERE account=1").fetchone(),('Original','Author',239))
        # Same scoped reads/updates as Library.clearMetadata; no file / source row is removed.
        self.db.execute("UPDATE tracks SET title=(SELECT title FROM source_tags WHERE account=1),artist=(SELECT artist FROM source_tags WHERE account=1),duration=(SELECT duration FROM source_tags WHERE account=1),album='',genre='' WHERE account=1 AND chat=2 AND message=3 AND uniqueId='file'")
        self.db.execute("DELETE FROM metadata_status WHERE account=?",(1,))
        self.assertEqual(self.db.execute("SELECT title,artist,duration,album FROM tracks WHERE account=1").fetchone(),('Original','Author',239,''))
        self.assertEqual(self.db.execute("SELECT album FROM tracks WHERE account=2").fetchone(),('Album',))
        self.assertEqual(self.db.execute("SELECT account FROM metadata_status").fetchall(),[(2,)])
        self.assertEqual(self.db.execute("SELECT count(*) FROM cache").fetchone()[0],2)
        self.assertEqual(self.db.execute("SELECT count(*) FROM sources").fetchone()[0],2)
    def test_metadata_index_scoped_and_invalidated_by_identity(self):
        self.db.execute("INSERT INTO sources(account,chat,name) VALUES(1,2,'Music'),(2,2,'Other')")
        self.insert(1,2,11); self.insert(1,4,12); self.insert(2,2,13)
        base,order=re.search(r"""val sql="(SELECT t\.\*,COALESCE\(m.state,'PENDING'\)[^"]+)"\+exclusion\+"([^"]+)" """.strip(),SOURCE).groups()
        query=base+order
        mark=re.search(r'INSERT OR REPLACE INTO metadata_status SELECT[^"]+',SOURCE).group()
        self.assertEqual(self.db.execute(query,(1,0,1)).fetchone()[2],11)
        self.db.execute(mark,("READY",0,1,2,11,"file","READY"))
        self.assertIsNone(self.db.execute(query,(1,0,1)).fetchone())
        # A late retry must not overwrite confirmed metadata.
        self.db.execute(mark,("RETRY",0,1,2,11,"file","RETRY"))
        self.assertIsNone(self.db.execute(query,(1,0,1)).fetchone())
        self.db.execute("UPDATE tracks SET uniqueId='new' WHERE account=1 AND chat=2 AND message=11")
        self.assertEqual(self.db.execute(query,(1,0,1)).fetchone()[13],"new")
        self.assertEqual(self.db.execute(query,(2,0,1)).fetchone()[2],13)
    def test_metadata_first_pass_before_cover_and_excludes_active(self):
        self.db.execute("INSERT INTO sources(account,chat,name) VALUES(1,2,'Music')")
        self.insert(1,2,11); self.insert(1,2,12); self.insert(1,2,13)
        self.db.execute("UPDATE tracks SET uniqueId='file2' WHERE message=12")
        self.db.execute("UPDATE tracks SET uniqueId='file3' WHERE message=13")
        base,order=re.search(r"""val sql="(SELECT t\.\*,COALESCE\(m.state,'PENDING'\)[^"]+)"\+exclusion\+"([^"]+)" """.strip(),SOURCE).groups()
        mark=re.search(r'INSERT OR REPLACE INTO metadata_status SELECT[^"]+',SOURCE).group()
        self.db.execute(mark,("PARTIAL",0,1,2,11,"file","PARTIAL"))
        self.assertEqual([r[2] for r in self.db.execute(base+order,(1,0,4))],[12,13,11])
        self.assertEqual([r[2] for r in self.db.execute(base+" AND t.uniqueId NOT IN (?)"+order,(1,0,"file2",4))],[13,11])
        self.db.execute(mark,("PARTIAL",100,1,2,11,"file","PARTIAL"))
        self.assertEqual([r[2] for r in self.db.execute(base+order,(1,99,4))],[12,13])
        self.assertEqual([r[2] for r in self.db.execute(base+order,(1,100,4))],[12,13,11])
    def test_audio_candidates_only_selected_account_and_sources(self):
        self.db.execute("INSERT INTO sources(account,chat,name) VALUES(1,2,'Music'),(2,4,'Other')")
        self.insert(1,2,11);self.insert(1,4,12);self.insert(2,4,13)
        self.db.execute("UPDATE tracks SET fileId=99 WHERE chat=4")
        sql=re.search(r'SELECT DISTINCT fileId,uniqueId FROM tracks[^"]+',SOURCE).group()
        self.assertEqual(self.db.execute(sql,(1,)).fetchall(),[(1,"file")])
if __name__=='__main__':unittest.main()
