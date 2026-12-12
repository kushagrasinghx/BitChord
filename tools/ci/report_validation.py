"""Expose bounded failure diagnostics through Actions annotations as well as artifacts."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


def escape(message: str) -> str:
    return message.replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A')


def diagnostics(root: Path, log: Path) -> str:
    failures = []
    for report in sorted(root.glob('*/build/test-results/**/TEST-*.xml')):
        try:
            suite = ET.parse(report).getroot()
        except (ET.ParseError, OSError):
            continue
        for case in suite.iter('testcase'):
            for problem in list(case.findall('failure')) + list(case.findall('error')):
                failures.append(
                    f"{case.get('classname', '')}.{case.get('name', '')}: "
                    f"{problem.get('message', '')}\n{(problem.text or '')[:1200]}"
                )
    compiler_errors = []
    summary = []
    causes = []
    context_remaining = 0
    if log.is_file():
        with log.open(errors='replace') as stream:
            for line in stream:
                text = line.rstrip()
                if '* What went wrong:' in text:
                    context_remaining = 18
                if context_remaining:
                    summary.append(text[:1000])
                    context_remaining -= 1
                if text.startswith('e:') and len(compiler_errors) < 15:
                    compiler_errors.append(text[:1000])
                if 'Caused by:' in text:
                    causes.append(text[:1000])
                    causes = causes[-4:]
    messages = failures[:5] + compiler_errors + summary[:22] + causes
    if messages:
        return '\n'.join(messages)[:9000]
    if log.is_file():
        # Build/configuration failures may have no XML reports.
        with log.open('rb') as stream:
            stream.seek(max(0, log.stat().st_size - 9000))
            return stream.read().decode('utf-8', errors='replace')
    return 'Validation failed before Gradle produced a log. Inspect preceding setup steps.'


if __name__ == '__main__':
    log = Path(sys.argv[1]) if len(sys.argv) > 1 else Path('player-tests.log')
    print('::error title=Player validation diagnostics::' + escape(diagnostics(Path('.'), log)))
