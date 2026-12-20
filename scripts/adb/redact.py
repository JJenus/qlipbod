#!/usr/bin/env python3
"""Redact what must not leave the machine from every file under a directory (in place).

Removes pairing links and secrets (k=, secret=, pin=), public IPv4 addresses, MAC addresses and SSIDs. Private ranges
(10/8, 172.16/12, 192.168/16, 127/8, 169.254/16) are kept because connectivity debugging needs them.
"""
import os
import re
import sys

PRIVATE = re.compile(r'^(10\.|127\.|192\.168\.|169\.254\.|172\.(1[6-9]|2\d|3[01])\.|0\.|255\.)')
IPV4 = re.compile(r'\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b')


def fix_ip(match):
    text = match.group(0)
    return text if PRIVATE.match(text) or any(int(part) > 255 for part in match.groups()) else 'x.x.x.x'


def redact(text):
    text = re.sub(r'qlipbod://pair\?\S*', 'qlipbod://pair?REDACTED', text)
    text = re.sub(r'\b(k|secret|pin)=[A-Za-z0-9]+', r'\1=REDACTED', text)
    text = IPV4.sub(fix_ip, text)
    text = re.sub(r'(?i)\b([0-9a-f]{2}:){5}[0-9a-f]{2}\b', 'xx:xx:xx:xx:xx:xx', text)
    text = re.sub(r'(?i)(ssid[=: ]+)("[^"]*"|\S+)', r'\1<redacted>', text)
    return text


def main(root):
    for base, _, files in os.walk(root):
        for name in files:
            path = os.path.join(base, name)
            try:
                with open(path, encoding='utf-8', errors='replace') as handle:
                    original = handle.read()
            except OSError:
                continue
            with open(path, 'w', encoding='utf-8') as handle:
                handle.write(redact(original))


if __name__ == '__main__':
    if len(sys.argv) != 2:
        sys.exit('usage: redact.py <directory>')
    main(sys.argv[1])
