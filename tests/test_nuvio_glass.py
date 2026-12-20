"""Offline checks of the real Nuvio provider reader, with a tiny Android contract double."""
from pathlib import Path
import subprocess, tempfile, unittest, os
SRC = Path(__file__).resolve().parents[1] / 'src/com/techgenius/tvoslauncher'

class GlassTests(unittest.TestCase):
    def test_provider(self):
        files = {
          'android/net/Uri.java': '''package android.net; public class Uri { public String url;
            public static Uri parse(String s){ Uri u=new Uri();u.url=s;return u;} }''',
          'android/content/Context.java': '''package android.content; public class Context {
            public Context getContentResolver(){return this;}
            public android.database.Cursor query(android.net.Uri u,Object x,Object y,Object z,Object t){return new android.database.Cursor(u.url);}}''',
          'android/database/Cursor.java': '''package android.database; public class Cursor {
            public static boolean deny; public static int closed; int i=-1; boolean preview; String col;
            public Cursor(String uri){preview=uri.endsWith("/preview_program");if(deny && preview)throw new SecurityException();}
            public boolean moveToNext(){return ++i < (preview?3:2);}
            public int getColumnIndex(String name){col=name;return 1;} public boolean isNull(int n){return false;}
            public String getString(int n){switch(col){case "package_name":return i==2?"other.app":"com.nuvio.tv";
                case "title":return i==0?"Shared":preview?"New episode":"Legacy";
                case "intent_uri":return "intent:"+getClass().getSimpleName()+(i==0?"same":preview?"preview":"old");
                case "season_display_number":return "2";case "episode_display_number":return "4";default:return null;}}
            public long getLong(int n){return col.equals("duration_millis")?600000:col.equals("last_playback_position_millis")?120000:col.equals("weight")?2147483646L+i:preview?0:10+i;}
            public void close(){closed++;}}''',
          'Probe.java': '''package com.techgenius.tvoslauncher; import android.database.Cursor; public class Probe {
            public static void main(String[] args) {
                var ctx=new android.content.Context();var rows=NuvioNext.load(ctx);
                if(rows.size()!=3 || !rows.get(0).title.equals("New episode"))throw new AssertionError("Missing or duplicated preview programs: "+rows.size());
                var r=rows.get(0);if(!"S2 E4".equals(r.episode)||r.remainingMin()!=8||r.progress()!=.2f||!r.intentUri.endsWith("preview"))throw new AssertionError("episode progress");
                r.durationMs=100000; if (r.remainingMin()!=-1)throw new AssertionError("synthetic percentage is not a runtime");
                Cursor.deny=true;if(NuvioNext.load(ctx).size()!=2||Cursor.closed!=3)throw new AssertionError("fallback/close");
            }}'''}
        work=Path(tempfile.mkdtemp(prefix='glass-probe-',dir=os.environ['TMPDIR']))
        for f,s in files.items():
            p=work/f;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(s)
        subprocess.run(['javac','-d','.',str(SRC/'NuvioNext.java'),*files],cwd=work,check=True)
        result=subprocess.run(['java','-cp','.','com.techgenius.tvoslauncher.Probe'],cwd=work,capture_output=True,text=True)
        self.assertEqual(result.returncode,0,result.stderr)

    def test_title_route(self):
        work=Path(tempfile.mkdtemp(prefix='glass-link-',dir=os.environ['TMPDIR']))
        (work/'Link.java').write_text('''package com.techgenius.tvoslauncher;
        public class Link {
            public static void main(String[] args) {
                if(!"nuvio://meta?type=movie&tmdb=550".equals(NuvioNext.titleUri("movie","550")))throw new AssertionError();
                if(!"nuvio://meta?type=series&tmdb=42".equals(NuvioNext.titleUri("tv","42")))throw new AssertionError();
                if(NuvioNext.titleUri("movie","5&x")!=null || NuvioNext.titleUri("misc","1")!=null)throw new AssertionError();
            }}''')
        src=(SRC/'NuvioNext.java').read_text()
        self.assertIn('static String titleUri(',src)
        subprocess.run(['javac','-cp','/opt/android-sdk/platforms/android-34/android.jar','-d','.',str(SRC/'NuvioNext.java'),'Link.java'],cwd=work,check=True)
        subprocess.run(['java','-cp','.:/opt/android-sdk/platforms/android-34/android.jar','com.techgenius.tvoslauncher.Link'],cwd=work,check=True)

if __name__=='__main__':unittest.main()
