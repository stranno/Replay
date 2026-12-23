"""Execute the actual Java v1 consumer and test schema/wiring without Android."""
import base64
import pathlib
import re
import shutil
import sqlite3
import subprocess
import tempfile
import unittest

ROOT=pathlib.Path(__file__).resolve().parents[1]
APP=ROOT/"app/src/main/java/replay/app"
LIB=(APP/"Library.kt").read_text()
IMPORT=(APP/"CatalogImporter.kt").read_text()

class CatalogProtocolTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("java"),"JDK required")
    def test_wire_and_quality(self):
        compiler=["javac"] if shutil.which("javac") else ["java","-m","jdk.compiler/com.sun.tools.javac.Main"]
        with tempfile.TemporaryDirectory() as output:
            picture=pathlib.Path(output)/"test.jpg"
            picture.write_bytes(base64.b64decode((ROOT/"tests/fixtures/catalog-art.b64").read_text()))
            files=["CatalogWire","CatalogJson","CatalogEntry","CatalogDocument","QualityVariants","AudioDsp"]
            subprocess.run(compiler+["-d",output]+[str(APP/(f+".java")) for f in files]+[str(ROOT/"tests/CatalogProtocolTest.java")],check=True)
            subprocess.run(["java","-cp",output,"replay.app.CatalogProtocolTest",str(ROOT/"tests/fixtures/replay-catalog-v1.example.json"),str(picture)],check=True)

    def test_v6_schema_migration_preserves_rows_and_column_order(self):
        db=sqlite3.connect(":memory:")
        creates=re.findall(r'db\.execSQL\("(CREATE [^"]+)"\)', LIB)
        for sql in creates:
            if "catalog_" in sql:continue
            if sql.startswith("CREATE TABLE tracks"):
                sql=sql.replace(", recordingId TEXT DEFAULT '', recordingDuration INTEGER DEFAULT 0, catalogBitrate INTEGER DEFAULT 0, albumArtist TEXT NOT NULL DEFAULT ''","")
            db.execute(sql)
        db.execute("INSERT INTO tracks(account,chat,message,topic,title,uniqueId) VALUES(1,2,3,4,'Old','unique')")
        for sql in re.findall(r'db\.execSQL\("(ALTER TABLE tracks ADD COLUMN (?:recordingId|recordingDuration|catalogBitrate)[^"]+)"\)',LIB):
            db.execute(sql)
        for sql in creates:
            if "catalog_" in sql:db.execute(sql)
        self.assertEqual([r[1] for r in db.execute("PRAGMA table_info(tracks)")][-4:],["genre","recordingId","recordingDuration","catalogBitrate"])
        self.assertEqual(db.execute("SELECT title,uniqueId,recordingId,recordingDuration FROM tracks").fetchone(),("Old","unique","",0))

    def test_v7_album_artist_migration_and_native_collisions(self):
        import json
        db=sqlite3.connect(":memory:")
        for sql in re.findall(r'db\.execSQL\("(CREATE [^"]+)"\)',LIB):
            db.execute(sql.replace(", albumArtist TEXT NOT NULL DEFAULT ''","") if sql.startswith("CREATE TABLE tracks") else sql)
        for msg,artist,album,topic in [(1,"A","OST",3),(2,"B","OST",3),(3,"A","Regular",3),(4,"C","OST",4),(5,"D","OST",3),(6,"E","OST",3)]:
            db.execute("INSERT INTO tracks(account,chat,topic,message,uniqueId,title,artist,album) VALUES(1,2,?,?,?,'Song',?,?)",(topic,msg,str(msg),artist,album))
            db.execute("INSERT INTO metadata_status VALUES(1,2,?,?,'READY',0)",(msg,str(msg)))
        # Only an exact current physical identity can supply the migrated credit.
        for msg,uid,tag in [(5,"5","Various Artists"),(6,"old","Stale Artist")]:
            db.execute("INSERT INTO catalog_entries VALUES(1,2,?,?,100,'digest',?,'123','flac',44100,2,1,1)",(msg,uid,json.dumps({"album_artist":tag})))
        db.execute(re.search(r'ALTER TABLE tracks ADD COLUMN albumArtist[^"]+',LIB).group())
        projection=re.search(r'SELECT t.rowid,c.tags FROM tracks t JOIN catalog_entries c ON [^"]+',LIB).group()
        for rowid,tags in db.execute(projection).fetchall():
            db.execute("UPDATE tracks SET albumArtist=? WHERE rowid=?",(json.loads(tags)["album_artist"],rowid))
        reset=re.search(r"""DELETE FROM metadata_status WHERE state='READY' AND EXISTS [^"]+""",LIB).group()
        db.execute(reset)
        self.assertEqual(db.execute("SELECT message,albumArtist FROM tracks ORDER BY message").fetchall(),[(1,""),(2,""),(3,""),(4,""),(5,"Various Artists"),(6,"")])
        self.assertEqual(db.execute("SELECT message FROM metadata_status ORDER BY message").fetchall(),[(3,),(4,),(5,)])
        self.assertEqual(db.execute("SELECT count(*) FROM catalog_entries").fetchone()[0],2)
        self.assertEqual(db.execute("SELECT count(*) FROM tracks").fetchone()[0],6)
        self.assertEqual([r[1] for r in db.execute("PRAGMA table_info(tracks)")][-2:],["catalogBitrate","albumArtist"])
        self.assertIn('add("albumArtist",albumArtist,"album_artist")',LIB)
        self.assertIn('e.tags["album_artist"]',LIB)
        self.assertIn('c.getString(20)=="PARTIAL"',LIB)

    def test_catalog_doc_cursor_and_metadata_transaction(self):
        db=sqlite3.connect(":memory:")
        for sql in re.findall(r'db\.execSQL\("(CREATE [^"]+)"\)',LIB):db.execute(sql)
        doc=re.search(r'INSERT OR REPLACE INTO catalog_documents VALUES\([^"]+',LIB).group()
        entry=re.search(r'INSERT OR REPLACE INTO catalog_entries VALUES\([^"]+',LIB).group()
        cursor=re.search(r'INSERT OR REPLACE INTO catalog_scan VALUES\([^"]+',LIB).group()
        db.execute("BEGIN")
        db.execute(entry,(1,2,3,"unique",110,"digest","{}", "100","flac",44100,2,1,1))
        db.execute(doc,(1,2,4,110,"digest"));db.execute(cursor,(1,2,4,0,110,110))
        db.rollback()
        for table in ("catalog_entries","catalog_documents","catalog_scan"):
            self.assertEqual(db.execute("SELECT count(*) FROM "+table).fetchone()[0],0)
        db.execute(entry,(1,2,3,"unique",110,"digest","{}", "100","flac",44100,2,1,1))
        db.execute(entry,(2,2,3,"unique",120,"digest","{}", "100","flac",44100,2,1,1))
        self.assertEqual(db.execute("SELECT catalogMessage FROM catalog_entries WHERE account=1 AND chat=2 AND message=3 AND uniqueId='unique'").fetchone(),(110,))
        self.assertIsNone(db.execute("SELECT catalogMessage FROM catalog_entries WHERE account=1 AND chat=2 AND message=3 AND uniqueId='replaced'").fetchone())

    def test_replacement_drops_explicit_projection(self):
        db=sqlite3.connect(":memory:")
        for sql in re.findall(r'db\.execSQL\("(CREATE [^"]+)"\)',LIB):db.execute(sql)
        db.execute("INSERT INTO tracks(account,chat,message,topic,title,artist,uniqueId,recordingId,recordingDuration,catalogBitrate) VALUES(1,2,3,4,'Old','Artist','old','sha256:old',180000,4000)")
        db.execute("INSERT INTO tracks(account,chat,message,topic,title,artist,uniqueId,recordingId,recordingDuration,catalogBitrate) VALUES(2,2,3,4,'Other','Artist','old','sha256:other',180000,4000)")
        sql=next(x for x in re.findall(r'd\.execSQL\("([^"]+)"',LIB) if x.startswith("UPDATE tracks SET recordingId="))
        db.execute(sql,("New","New artist",182,1,2,3))
        self.assertEqual(db.execute("SELECT title,recordingId,recordingDuration,catalogBitrate FROM tracks WHERE account=1").fetchone(),("New","",0,0))
        self.assertEqual(db.execute("SELECT recordingId FROM tracks WHERE account=2").fetchone(),("sha256:other",))

    def test_scoped_trusted_import_and_live_join(self):
        self.assertIn('getBoolean("enabled",false)',IMPORT)
        self.assertIn("sender.userId==a",IMPORT)
        self.assertIn("sender.chatId.toString() in trusted(a)",IMPORT)
        self.assertLess(IMPORT.index("if(!accepted(a,m))"),IMPORT.index("TdApi.DownloadFile("))
        self.assertIn("for(source in Library.sources(a))",IMPORT)
        self.assertIn("Telegram.history(key.chat,scope,cursor)",IMPORT)
        self.assertIn("Telegram.call(TdApi.GetMessage(s.chat,e.message))",IMPORT.replace("{!safe(a)}",""))
        self.assertIn("audio.remote.uniqueId!=t.unique",IMPORT)
        self.assertIn("actualName!=e.file",IMPORT)
        self.assertIn("rawTopic(live,topics,forum)!=h.topic",IMPORT)
        self.assertIn("if(!Library.catalogMayApply(t,m.id,e.digest))",IMPORT)
        self.assertIn("Library.catalogSeen(a,s,m.id,h.digest)",IMPORT)
        self.assertIn("if(e.backgroundReady&&artworkOk)metadataMark(t,\"READY\")",LIB)
        self.assertIn("!Downloads.isClearing",LIB)
        self.assertIn("if(CatalogImporter.enabled(account))CatalogImporter.scan",LIB)
        self.assertIn("catalogUsable(t)",(APP/"MetadataIndexer.kt").read_text())

    def test_reverify_only_current_or_newer_entry(self):
        db=sqlite3.connect(":memory:")
        for sql in re.findall(r'db\.execSQL\("(CREATE [^"]+)"\)',LIB):db.execute(sql)
        db.execute("INSERT INTO catalog_entries VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",(1,2,3,"unique",110,"digest","{}", "100","flac",44100,2,1,1))
        sql=re.search(r'SELECT catalogMessage,digest FROM catalog_entries WHERE [^"]+',LIB).group()
        def may_apply(doc,digest,account=1,identity="unique"):
            row=db.execute(sql,(account,2,3,identity)).fetchone()
            return row is None or row[0]<doc or (row[0]==doc and row[1]==digest)
        self.assertTrue(may_apply(110,"digest"))
        self.assertFalse(may_apply(110,"different"))
        self.assertFalse(may_apply(109,"digest"))
        self.assertTrue(may_apply(111,"new"))
        self.assertTrue(may_apply(109,"digest",account=2))
        self.assertTrue(may_apply(109,"digest",identity="replaced"))
        self.assertIn('it.getLong(0)<doc||(it.getLong(0)==doc&&it.getString(1)==digest)',LIB)
        self.assertIn('!catalogMayApply(t,doc,e.digest)',LIB)
        self.assertIn('val complete=e.complete&&artworkOk',LIB)
        self.assertIn('if(complete&&!e.tags["lyrics"].isNullOrBlank())',LIB)

    def test_verify_catalogs_preserves_cached_metadata_and_other_accounts(self):
        db=sqlite3.connect(":memory:")
        for sql in re.findall(r'db\.execSQL\("(CREATE [^"]+)"\)',LIB):db.execute(sql)
        for account in (1,2):
            db.execute("INSERT INTO catalog_scan VALUES(?,?,?,?,?,?)",(account,2,4,0,110,110))
            db.execute("INSERT INTO catalog_documents VALUES(?,?,?,?,?)",(account,2,4,110,"digest"))
            db.execute("INSERT INTO catalog_entries VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",(account,2,3,"unique",110,"digest","{}", "100","flac",44100,2,1,1))
            db.execute("INSERT INTO tracks(account,chat,message,uniqueId,title,recordingId) VALUES(?,2,3,'unique','Song','explicit')",(account,))
        verify=LIB.split("internal fun catalogVerify(a:Long)",1)[1].split("internal fun catalogSeen",1)[0]
        self.assertIn("catalogResetScan(a)",verify)
        self.assertIn('d.delete("catalog_documents","account=?",arrayOf("$a"))',verify)
        db.execute("DELETE FROM catalog_scan WHERE account=?",(1,))
        db.execute("DELETE FROM catalog_documents WHERE account=?",(1,))
        for table in ("catalog_scan","catalog_documents"):
            self.assertEqual(db.execute("SELECT account FROM "+table).fetchall(),[(2,)])
        self.assertEqual(db.execute("SELECT count(*) FROM catalog_entries").fetchone()[0],2)
        self.assertEqual(db.execute("SELECT title,recordingId FROM tracks WHERE account=1").fetchone(),("Song","explicit"))

    def test_verification_and_diagnostics_wiring(self):
        ui=(APP/"MainActivity.kt").read_text()
        settings=ui.split("private fun catalogSettings()",1)[1].split("private fun metadataNetwork()",1)[0]
        self.assertIn('setNeutralButton("Verify catalogs",null)',settings)
        self.assertIn("if(verify)CatalogImporter.requestVerify(account)",settings)
        self.assertLess(settings.index("dialog.dismiss();sync()"),settings.index("MetadataIndexer.resume()"))
        self.assertIn('p.getInt("wireRevision",0)<2',IMPORT)
        self.assertIn("Library.catalogVerify(a)",IMPORT)
        self.assertIn("return Result(fileId=f.id)",IMPORT)
        self.assertIn("Catalog rejects:",IMPORT)
        self.assertIn("gzip bytes read",IMPORT)

if __name__=="__main__":unittest.main()
