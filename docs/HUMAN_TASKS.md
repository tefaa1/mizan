# Human tasks

What only the owner (or a person the owner names) can do. No build agent has done any of these, and no page claims
otherwise.

## Before showing Mizan as finished

1. **Put it under version control and push it.** The folder is not a git repository, so every Proof artifact is stamped
   "uncommitted" and the CI workflow (`.github/workflows/ci.yml`) has never run. After the first commit, run CI, then
   `scripts/proof-artifacts.sh` again so that the stamps name a commit.
2. **Measure on a quiet machine.** Stop the other projects, then run `scripts/spikes.sh` and `scripts/bench.sh`. Spike
   (a) missed its target of 5,000 postings/s; decide whether to tune it or to change the target. Benchmarks not run read
   "missing".
3. **Record the demo.** The 60-second cut (`docs/PRODUCT.md` section 12) and the README GIF.
4. **Deploy the hosted demo,** if wanted: `deploy/README.md`. It needs a host, a domain, TLS and secrets, and its first
   deployment is also the first test of those files.

## Before claiming anything about AI

5. **Check the price table** (`app.ai.prices` in `application.yaml`) and the model name against the provider's current list.
6. **Run the live evals with your own credential** (`eval/README.md`), read the results, commit them, then decide whether
   assist B is worth enabling: it must beat the rule baseline of 48/60 held-out items at 48/48 precision.
7. **Decide on data protection first:** a real file sent to a model leaves the machine, masked as SECURITY.md describes. Read
   its known gaps, and get the client's consent and a processing agreement.

## Before a real client uses it

8. **Have an accountant verify the country packs:** VAT codes, withholding categories and rates, holidays (the lunar dates
   are estimates), claim windows, retention periods.
9. **Validate a pain.001 file** against the official ISO 20022 schema and the client's bank; the build uses a hand-written
   subset of that schema, and no bank has accepted a file.
10. **Collect anonymized real statement layouts,** with permission. All layouts here are generated.
11. **Walk an invitation and a first login in `prod` mode,** set real secrets, and arrange backups, monitoring and an
    independent security review.
12. **Do the interviews and pilots** of `docs/BUSINESS.md` section 7, the supplier-portal assumption included.
