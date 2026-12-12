from pathlib import Path
import tempfile
import unittest
from report_validation import diagnostics, escape


class ValidationReportTest(unittest.TestCase):
    def test_escapes_workflow_command_characters(self):
        self.assertEqual('a%25%0D%0Ab', escape('a%\r\nb'))

    def test_preserves_test_and_compiler_failures(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            report = root / 'shared/build/test-results/jvmTest/TEST-example.xml'
            report.parent.mkdir(parents=True)
            report.write_text('<testsuite><testcase classname="Example" name="check"><failure message="expected 1">trace</failure></testcase></testsuite>')
            log = root / 'build.log'
            log.write_text('e: Example.kt:1: Unresolved reference\n' + 'stack trace\n' * 2000)
            message = diagnostics(root, log)
            self.assertIn('Example.check: expected 1', message)
            self.assertIn('Unresolved reference', message)

    def test_preserves_gradle_cause_not_only_failed_task_name(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            log = root / 'build.log'
            log.write_text('* What went wrong:\nExecution failed for task compile.\n> Kotlin daemon crashed\n' +
                           'trace\n' * 2000 + 'Caused by: java.lang.OutOfMemoryError\n')
            message = diagnostics(root, log)
            self.assertIn('Kotlin daemon crashed', message)
            self.assertIn('Caused by: java.lang.OutOfMemoryError', message)

    def test_log_fallback_is_bounded(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            log = root / 'build.log'
            log.write_text('x' * 10000)
            self.assertEqual(9000, len(diagnostics(root, log)))

    def test_missing_logs_and_malformed_xml_do_not_crash(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            report = root / 'shared/build/test-results/jvmTest/TEST-broken.xml'
            report.parent.mkdir(parents=True)
            report.write_text('<broken')
            self.assertIn('before Gradle', diagnostics(root, root / 'missing.log'))


if __name__ == '__main__':
    unittest.main()
