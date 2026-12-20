"""Exercise the real sleep dispatch against a fake service and guard TV routes."""
from pathlib import Path
import subprocess
import tempfile
import unittest

SRC = Path(__file__).resolve().parents[1] / 'src/com/techgenius/tvoslauncher'


class TvControls(unittest.TestCase):
    def test_power_never_fakes_standby_on_lushan(self):
        src = (SRC / 'SleepReceiver.java').read_text()
        dispatch = src[src.index('    static boolean sleepNow('):src.index('    static PendingIntent pending(')]
        stub = """class TestPower {
            static class Context {}
            static class PowerService {
                static boolean ready;
                static boolean sleep() { return ready; }
            }
            static class ControlPanelOverlay {
                static boolean tv = true, blanked;
                static boolean isLushan() { return tv; }
                static boolean showScreenOff(Context c) { blanked = true; return true; }
            }
            static class Toast {
                static int LENGTH_LONG;
                static Toast makeText(Context c, String msg, int len) { return new Toast(); }
                void show() {}
            }
            static class I18n { static String s(Context c, String en, String tr) {return en;} }
        """ + dispatch + """
            public static void main(String[] args) {
                Context c = new Context();
                PowerService.ready = true;
                if (!sleepNow(c) || ControlPanelOverlay.blanked) throw new AssertionError("black overlay");
                PowerService.ready = false;
                if (sleepNow(c) || ControlPanelOverlay.blanked) throw new AssertionError("false success");
                ControlPanelOverlay.tv = false;
                if (!sleepNow(c) || !ControlPanelOverlay.blanked) throw new AssertionError("projector");
            }
        }"""
        work = Path(tempfile.mkdtemp(prefix='tv-power-'))
        probe = work / 'TestPower.java'
        probe.write_text(stub)
        subprocess.run(['java', '-XX:ActiveProcessorCount=2', str(probe)], cwd=work, check=True, timeout=20)

    def test_focus_after_panel_layout(self):
        src = (SRC / 'MainActivity.java').read_text()
        body = src[src.index('void showControlCenter()'):src.index('interface Status', src.index('void showControlCenter()'))]
        self.assertIn('pickerLayer == layer', body)
        self.assertIn('!cells.contains(getCurrentFocus())', body)
        self.assertIn('withEndAction', body)

    def test_direct_accessories(self):
        src = (SRC / 'ControlPanelOverlay.java').read_text()
        route = src[src.index('public static void openBluetoothSettings'):src.index('public static void openSoundSettings')]
        self.assertIn('content://com.android.tv.settings.accessories.sliceprovider/general', route)
        self.assertLess(route.index('launchCustomAction'), route.index('android.settings.SLICE_SETTINGS'))
        self.assertLess(route.index('android.settings.SLICE_SETTINGS'), route.index('AddAccessoryActivity'))
        self.assertIn('openBluetoothSettings(host)', (SRC / 'SceneHome.java').read_text())
        self.assertIn('openBluetoothSettings(a)', (SRC / 'SearchPanel.java').read_text())

    def test_other_settings(self):
        search = (SRC / 'SearchPanel.java').read_text()
        self.assertIn('ACTION_MANAGE_APPLICATIONS_SETTINGS', search)
        self.assertIn('AmbientPreviewActivity.class', search)
        controls = (SRC / 'ControlPanelOverlay.java').read_text()
        self.assertIn('"Standby"', controls)
        self.assertIn('setContentDescription', controls)


if __name__ == '__main__':
    unittest.main()
