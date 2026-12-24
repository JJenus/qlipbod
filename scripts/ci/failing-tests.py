#!/usr/bin/env python3
"""Print every failing or erroring test from Gradle's JUnit XML reports, with the message and the first stack lines."""
import glob
import sys
import xml.etree.ElementTree as ET

found = 0
for path in sorted(glob.glob('**/build/test-results/**/TEST-*.xml', recursive=True)):
    try:
        root = ET.parse(path).getroot()
    except ET.ParseError:
        continue
    for case in root.iter('testcase'):
        for kind in ('failure', 'error'):
            node = case.find(kind)
            if node is None:
                continue
            found += 1
            message = (node.get('message') or '').strip().replace('\n', ' ')[:400]
            trace = '\n'.join((node.text or '').strip().splitlines()[:8])
            print(f"### {case.get('classname')}.{case.get('name')}  [{kind}]")
            print(f"message: {message}")
            print('```')
            print(trace)
            print('```\n')
if not found:
    print('(no failing tests found in the XML reports; the failure is in compilation or another step)')
sys.exit(0)
