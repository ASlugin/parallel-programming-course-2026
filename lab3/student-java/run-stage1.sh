#!/usr/bin/env bash
# Sequential stage 1 search. Compile first with ./build.sh.
#   ./run-stage1.sh
#   ./run-stage1.sh --query 1
#   ./run-stage1.sh --output results/sequential.txt
#   ./run-stage1.sh --impl threads --threads 4 --output results/threads.txt
#   ./run-stage1.sh --impl threads --threads 4 --query 1 --stats
#   ./run-stage1.sh --impl forkjoin --threads 4 --threshold 1 --output results/forkjoin.txt
#   ./run-stage1.sh --impl forkjoin --threads 4 --threshold 1 --query 1 --stats
# Results also appear in stage1-output.txt by default (relative to this script).
set -euo pipefail
cd "$(dirname "$0")"
exec java -Xmx2g -cp "out${CP:+:$CP}" lab3.stage1.Stage1Main --data ../data "$@"
