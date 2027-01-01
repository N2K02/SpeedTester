#!/usr/bin/env python3
"""Render explicitly curated, channel-specific release notes; never dump git history."""
import re
import sys
from pathlib import Path

SECTIONS=("Experimental", "Stable")
BASE=re.compile(r"<!-- Compared with: (none|v[0-9]+\.[0-9]|experimental-pr-[0-9]+-run-[0-9]+) -->")
BULLET=re.compile(r"- (Added|Fixed|Improved|Changed): [^\s].{0,175}")

def parse_notes(text):
    if len(text.encode("utf-8"))>4096:
        raise ValueError("Release notes exceed the bounded document size")
    result={}
    section=None
    for raw in text.splitlines():
        line=raw.strip()
        if not line or line=="# Release notes": continue
        if line.startswith("## "):
            section=line[3:]
            if section not in SECTIONS or section in result:
                raise ValueError("Expected unique Experimental and Stable sections")
            result[section]=[None,[]]
        elif section is None:
            raise ValueError("Content outside channel")
        elif (match:=BASE.fullmatch(line)):
            if result[section][0] is not None or result[section][1]:
                raise ValueError("One comparison baseline before bullets")
            result[section][0]=match.group(1)
        elif BULLET.fullmatch(line) and result[section][0] is not None:
            if re.search(r"\b[0-9a-fA-F]{12,40}\b",line):
                raise ValueError("Release notes must be user-facing, not commit hashes")
            result[section][1].append(line)
        else:
            raise ValueError("Expected concise Added/Fixed/Improved/Changed bullet")
    if set(result)!=set(SECTIONS):
        raise ValueError("Both channels must have independent notes")
    for section,(base,bullets) in result.items():
        if not base or not 1<=len(bullets)<=8 or len(set(bullets))!=len(bullets):
            raise ValueError("Each channel needs 1–8 distinct bullets and a baseline")
        if section=="Stable" and base.startswith("experimental"):
            raise ValueError("Stable baseline must be stable")
    return result

def render(text,channel,expected):
    base,bullets=parse_notes(text)[channel]
    if base!=expected:
        raise ValueError(f"{channel} notes compare with {base}, but previous release is {expected}; curate the actual delta first")
    return "\n".join(bullets)

if __name__=="__main__":
    try:
        channel,expected=sys.argv[1:3]
        print(render(Path("RELEASE_NOTES.md").read_text(),channel,expected))
    except (ValueError,KeyError,IndexError) as error:
        sys.exit(str(error))
