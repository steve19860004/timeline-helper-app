#!/usr/bin/env bash
mkdir -p shots
export SHZ=$(ls shz/*.apk | grep -iE 'universal|x86_64' | head -1); [ -z "$SHZ" ] && export SHZ=$(ls shz/*.apk | head -1)
set -o pipefail
python3 .github/uitest/uitest.py 2>&1 | tee shots/log.txt
