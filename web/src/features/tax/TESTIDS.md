# Test ids of the tax feature

| Screen | Route | Test ids |
| --- | --- | --- |
| 34 E-invoices | `/app/e-invoices` | `einvoices-direction-<RECEIVED\|SENT>`, `einvoices-sync`, `einvoices-mock-label`, `einvoices-table`, `einvoice-row-<internalId>` |
| 34 Tie-out | `/app/e-invoices/tie-out` | `tieout-row-<providerCode>`, `tieout-status-<providerCode>`, `tieout-confirm-<providerCode>` |
| 34 Coverage | `/app/e-invoices/coverage` | `coverage-finding-<type>-<orderNumber or externalUuid>`, `coverage-resolve-<same>`, `coverage-comparison`, `coverage-unresolved-count` |
| R2c KSA | `/app/e-invoices/ksa` | `tax-ksa-upload`, `tax-ksa-status`, `tax-ksa-check-<code>`, `tax-ksa-qr-bill`, `tax-ksa-qr-text`, `tax-ksa-qr-submit`, `tax-ksa-list`, `tax-ksa-row-<internalId>` |
| 33 Returns | `/app/vat-returns` | `vat-returns-build`, `vat-returns-period-select`, `vat-returns-row-<kind>-<periodCode>` |
| 33 Return | `/app/vat-returns/:id` | `vat-return-state` (data-state), `vat-return-box-<box>`, `vat-return-box-<box>-<taxCode>`, `vat-return-lines`, `vat-return-line-source-<postingId>`, `vat-return-review`, `vat-return-lock`, `vat-return-file`, `vat-return-filing-reference`, `vat-return-snapshot-hash`, `vat-return-ties-out` (data-state true/false), `vat-return-settlement-journal`, `vat-return-tax-payment` |

Nav: `nav-e-invoices` (section payables), `nav-vat-returns` (section close).
