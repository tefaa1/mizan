# Benchmark runs

`scripts/bench.sh` writes one stamped file per run here (`<date>-<host>.json`); the Proof page shows the newest. Commit
only files the script wrote. A run on a busy machine is stamped `quiet: false` and is shown without a verdict. The harness
measures the demo seed, so targets written for the scale data set get no verdict either.
