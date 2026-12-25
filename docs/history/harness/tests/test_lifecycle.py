import unittest
from report import lifecycle_values, quit_values
from run import exit_times


class LifecycleReports(unittest.TestCase):
    sample = ('LIFE title_ms=3240\n'
              'LIFE first_ns=12000000 near_ns=18000000 settle_ns=1800000000 swaps=190 missing_3x3=1 no_draw=0 incomplete_mesh=4\n'
              'LIFE last_write_ns=72000000 click_reopened_ns=120000000\n')

    def check(self, log, **extra):
        info = dict(elapsed=4.4, quit_trial=True, **extra)
        values = dict(click_title_ms=54, reopen_ms=66)
        lifecycle_values(info, values, log)
        return values

    def test_overlapping_write(self):
        values = self.check(self.sample)
        self.assertEqual(values['last_write_ms'], 72)
        self.assertEqual(values['incomplete_mesh'], 4)
        self.assertEqual(values['first_ms'], 12)

    def test_incomplete_and_misordered(self):
        for bad in (self.sample*2, self.sample.replace('title_ms', 'missing'),
                    self.sample.replace('72000000','130000000'),
                    self.sample.replace('no_draw=0','no_draw=190'),
                    self.sample.replace('near_ns=18000000','near_ns=8000000')):
            with self.assertRaises(ValueError):
                self.check(bad)

    def test_diagnostics_and_faults_excluded(self):
        for name in ('dimensions', 'exit_at_menu', 'write_fault', 'cds', 'stream_audit'):
            with self.assertRaises(ValueError):
                self.check(self.sample, **{name:True})
        with self.assertRaises(ValueError):
            self.check('Picked up JAVA_TOOL_OPTIONS: -XX:StartFlightRecording\n'+self.sample)

    def test_force_receipt(self):
        info=dict(elapsed=4.4, lifecycle=True, quit_trial=True)
        event='QUIT open=91000000 click=54000000 return=14000000 idleReturn=false idleTitle=false reopen=66000000 edits=81'
        values=quit_values(info,event)
        menu='LIFE menu_begin_ns=20000000 menu_end_ns=42000000 earlier_swaps=0\n'
        lifecycle_values(info,values,self.sample+menu+'LIFE force_ns=97000000',include_force=True)
        self.assertEqual(values['menu_begin_ms'],20)
        with self.assertRaises(ValueError):
            lifecycle_values(info,values,self.sample+menu.replace('42000000','65000000'))
        self.assertEqual(values['force_ms'],97)
        for bad in ('LIFE force_ns=1','LIFE force_ns=120000001','LIFE force_ns=72000000\n'*2):
            with self.assertRaises(ValueError):
                self.check(self.sample+bad)
        with self.assertRaises(ValueError):
            quit_values(info,event.replace('edits=81','edits=80'))

    def test_process_exit_clock(self):
        row = 'FIXTURE shutdown from menu click_ns=3000000 menu_ns=7000000\n'
        self.assertEqual(exit_times(row, 100, 12000000), dict(click_exit_ms=9, menu_exit_ms=5))
        for bad in (row*2, '', row.replace('3000000', '8000000'),
                    row.replace('7000000', '12000001'), 'Picked up JAVA_TOOL_OPTIONS\n'+row):
            with self.assertRaises(ValueError):
                exit_times(bad, 100, 12000000)
