#!/usr/bin/env python3
"""Print Android lint errors (and warnings that look relevant) from the XML or text reports Gradle wrote."""
import glob
import xml.etree.ElementTree as ET

printed = 0
for path in sorted(glob.glob('**/build/reports/lint-results*.xml', recursive=True)):
    try:
        root = ET.parse(path).getroot()
    except ET.ParseError:
        continue
    for issue in root.iter('issue'):
        severity = issue.get('severity', '')
        if severity not in ('Error', 'Fatal'):
            continue
        location = issue.find('location')
        where = f"{location.get('file')}:{location.get('line')}" if location is not None else '?'
        print(f"### [{severity}] {issue.get('id')} at {where}")
        print(issue.get('message', '').strip())
        print()
        printed += 1
if not printed:
    for path in sorted(glob.glob('**/build/reports/lint-results*.txt', recursive=True)):
        print(f"--- {path}")
        print(open(path, errors='replace').read()[:6000])
        printed += 1
if not printed:
    print('(no lint report found)')
