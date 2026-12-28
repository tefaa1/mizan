# ADR-021: What leaves the machine for a model, and what a model's quote must prove

- Status: accepted (R3). Extends ADR-014.

## Context
Assist A needs a file's structure, assist B the narration of leftover bank lines. Both can hold names, phones and account
numbers. A model can also be confidently wrong, so a quote that is merely present in the text proves little.

## Decision
- **Mask by content, not by header.** Cells and narrations are masked before the prompt is built, and the gateway scans
  the finished prompt again and refuses the call when personal data is left. Text is sent only as a header (above the
  first data-like row), as a label of a sheet with at most two cells per row, or as a low-cardinality value.
- **A known reference is not personal data.** A statement number of ten digits looks like an account number. The prompt
  names the batch references it contains, and only a whole match of one of them is let through.
- **A quote must carry evidence.** For a payer alias it is made of whole words of the narration, has at least four letters
  or digits, and resembles a name of the provider. A narration that names another open batch refuses the suggestion.
- **The event stream only announces.** `ai-trace` reaches every reader in the tenant, so it carries the correlation id,
  sequence number and kind. The content is read through the entity-scoped GET.

## Consequences
- A person's name in free text without a phone or account number cannot be recognized by a pattern. In a two-column
  sheet, or above the data, it would be sent. SECURITY.md lists this as a known gap.
- Provider codes shorter than four characters cannot serve as alias evidence; such lines stay manual.
