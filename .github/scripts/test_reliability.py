"""Synthetic dumpsys regression cases; actual service/UI checks still run on the emulator."""
import unittest
from unittest.mock import patch
import reliability as r


class FocusTests(unittest.TestCase):
    def test_current_focus(self):
        text = "  mCurrentFocus=Window{f00 u0 com.example/.MainActivity}\n  mFocusedApp=ActivityRecord{old u0 com.other/.Main t4}\n"
        self.assertEqual(r.active_package(text, "mCurrentFocus"), ("com.example", True))

    def test_current_focus_other_package_does_not_match_prefix(self):
        text = "  mCurrentFocus=Window{f00 u0 com.example.other/.Main}\n"
        self.assertEqual(r.active_package(text, "mCurrentFocus"), ("com.example.other", True))

    def test_history_and_missing_fields_are_not_current(self):
        text = "  ActivityRecord{abc u0 com.example/.Main}\n  mLastFocusedApp=ActivityRecord{abc u0 com.example/.Main}"
        self.assertEqual(r.active_package(text, "mCurrentFocus"), (None, False))

    def test_explicit_null_never_falls_back(self):
        with patch.object(r, "shell", return_value="  mCurrentFocus=null") as call:
            self.assertIsNone(r.focus())
            call.assert_called_once_with("dumpsys window")

    def test_ambiguous_records_fail_closed(self):
        text = "  mCurrentFocus=Window{f00 u0 com.example/.Main}\n  mCurrentFocus=Window{f01 u0 com.other/.Main}"
        self.assertEqual(r.active_package(text, "mCurrentFocus"), (None, True))

    def test_full_window_then_top_resumed_when_current_field_unavailable(self):
        data = ["  mFocusedApp=ActivityRecord{abc u0 com.old/.Main}",
                "    topResumedActivity=ActivityRecord{def u0 com.example/.Main t1}"]
        with patch.object(r, "shell", side_effect=data):
            self.assertEqual(r.focus(), "com.example")

    def test_full_window_preferred_over_resumed_activity(self):
        with patch.object(r, "shell", return_value="  mCurrentFocus=Window{abc u0 com.android.launcher3/.Launcher}") as call:
            self.assertEqual(r.focus(), "com.android.launcher3")
            call.assert_called_once_with("dumpsys window")


class WakeTests(unittest.TestCase):
    def test_current_app_window_figures_in_result(self):
        dump = """WINDOW MANAGER WINDOWS
  Window #0 Window{abc u0 com.speedtester.app/.MainActivity}:
    mAttrs={ty=BASE_APPLICATION
      fl=KEEP_SCREEN_ON HARDWARE_ACCELERATED}
"""
        self.assertTrue(r.app_keeps_screen_on(dump, "com.speedtester.app"))
        self.assertEqual(len(r.app_windows(dump, "com.speedtester.app")), 1)

    def test_other_app_and_similar_package_ignore_flags(self):
        dump = """WINDOW MANAGER WINDOWS
  Window #0 Window{abc u0 com.android.launcher3/.Launcher}:
      fl=KEEP_SCREEN_ON
  Window #1 Window{def u0 com.speedtester.app.preview/.MainActivity}:
      fl=KEEP_SCREEN_ON
  Window #2 Window{ghi u0 com.speedtester.app/.MainActivity}:
      fl=HARDWARE_ACCELERATED
      mLastFlags=KEEP_SCREEN_ON
"""
        self.assertFalse(r.app_keeps_screen_on(dump, "com.speedtester.app"))
        self.assertEqual(len(r.app_windows(dump, "com.speedtester.app")), 1)

    def test_missing_dump_not_success(self):
        with self.assertRaises(AssertionError):
            r.app_keeps_screen_on("dumpsys failed", "com.speedtester.app")

    def test_app_removed_but_launcher_keeps_screen_on(self):
        dump = """WINDOW MANAGER WINDOWS
  Window #0 Window{abc u0 com.android.launcher3/.Launcher}:
      fl=KEEP_SCREEN_ON
"""
        self.assertFalse(r.app_keeps_screen_on(dump, "com.speedtester.app"))
        self.assertEqual(r.app_windows(dump, "com.speedtester.app"), [])

    def test_task_record_exact_package_not_history_or_prefix(self):
        dump = """ACTIVITY MANAGER ACTIVITIES
    * Hist #1: ActivityRecord{abc u0 com.speedtester.app/.MainActivity t4}
      mLastPausedActivity=ActivityRecord{def u0 com.other/.MainActivity t4}
    * Hist #0: ActivityRecord{ghi u0 com.speedtester.app.preview/.MainActivity t3}
"""
        self.assertTrue(r.app_activity_in_task(dump, "com.speedtester.app"))
        self.assertFalse(r.app_activity_in_task(dump, "com.other"))
        self.assertFalse(r.app_activity_in_task(dump, "com.speedtester"))

    def test_missing_activity_dump_not_success(self):
        with self.assertRaises(AssertionError):
            r.app_activity_in_task("dumpsys failed", "com.speedtester.app")


if __name__ == "__main__":
    unittest.main()
