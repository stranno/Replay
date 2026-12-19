"""Exercise the actual cache migration and exact-version acknowledgement SQL."""
import pathlib, re, sqlite3, unittest

SRC=(pathlib.Path(__file__).resolve().parents[1]/"app/src/main/java/replay/app/Lyrics.kt").read_text()
def sql(prefix):
    return re.search(r'(?:db|d)\.execSQL\("('+re.escape(prefix)+r'[^"]*)"',SRC).group(1)

class LyricCloudTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(":memory:")
        create=sql("CREATE TABLE remote")
        self.db.execute(create.replace(", cloud INTEGER NOT NULL DEFAULT 0, accessed INTEGER NOT NULL DEFAULT 0",""))
        self.db.execute("INSERT INTO remote VALUES(1,'fp','FOUND','LRCLIB','old',1,999,100)")
        for prefix in ("ALTER TABLE remote ADD COLUMN cloud","ALTER TABLE remote ADD COLUMN accessed","UPDATE remote SET accessed=touched"):
            self.db.execute(sql(prefix))
    def test_existing_cache_becomes_pending(self):
        self.assertEqual(self.db.execute("SELECT raw,cloud,accessed FROM remote").fetchone(),("old",0,100))
    def test_confirm_does_not_ack_newer_content(self):
        ack=sql("UPDATE remote SET cloud=1 WHERE account=? AND fingerprint=? AND source=? AND raw=? AND quality=? AND touched=?")
        self.db.execute(sql("INSERT OR REPLACE INTO remote"),(1,"fp","FOUND","LRCLIB","new",2,999,200,0,200))
        self.db.execute(ack,(1,"fp","LRCLIB","old",1,100))
        self.assertEqual(self.db.execute("SELECT raw,cloud FROM remote").fetchone(),("new",0))
        self.db.execute(ack,(1,"fp","LRCLIB","new",2,200))
        self.assertEqual(self.db.execute("SELECT raw,cloud FROM remote").fetchone(),("new",1))
    def test_remote_import_is_not_pending(self):
        self.db.execute(sql("INSERT OR REPLACE INTO remote"),(2,"fp","FOUND","LRCLIB","remote",2,999,100,1,200))
        self.assertEqual(self.db.execute("SELECT account FROM remote WHERE status='FOUND' AND cloud=0").fetchall(),[(1,)])
