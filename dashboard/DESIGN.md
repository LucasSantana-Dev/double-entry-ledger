# Ledger Lab interface

The dashboard is an offline product app for engineers reviewing the ledger. The primary task is to select a simulated transfer, verify its paired entries and follow delivery to the statement. A second task is to run a burst and understand its outcome.

## Identity and layout

The approved Ledger Lab Encaixe lockup and favicon identify the dashboard. The indigo accent, mint status color and system type stack carry over from the existing dashboard. The baseline had four separate summary tiles with colored icons competing with the primary action. The shared summary surface groups counts and timings with rules and aligned figures. An indigo edge and the transaction ID identify the selected row. The inspector places the debit and credit together with signed values. Color supplements the words and signs.

| Role | Tokens and use |
|---|---|
| Color | Canvas `#f7f8fc`, white panels, ink `#17192c`, muted text `#5d6579`, and dividers `#e5e8f0`. Indigo `#4e43d1` for actions and focus. Mint `#e7f8ef` and `#087055` for successful states. Error text `#982d36` on `#fff0f1`. |
| Type | Inter, platform UI faces and sans-serif. Base 14px at 1.5 leading. Page heading 28-39px at 1.15 with slight tightening. Section headings 17.5px at 1.22. Numeric figures use tabular digits. |
| Spacing | 16px panel gap, 20px panel inset, 12px gap and inset on phones. Keep labels next to the value or action they describe. |
| Radius and motion | 13px panels, 8px controls and rounded status chips. Status changes are immediate and do not require animation. |

## Interaction and verification

Tab starts with the main-content skip link and reaches the burst action and journal controls in reading order. Journal buttons select a transfer. On narrow screens the inspector receives focus and provides a link back. The selected state stays visible on hover and keyboard focus. The run action shows processed requests and offers a stop control while work is in progress. Stopping preserves committed transfers. Reset requires confirmation and escape dismisses it. Form feedback identifies the field to correct.

Review the seeded view and a completed or stopped burst at desktop and phone widths. Check that 320px layouts can fit long account names and values, that the selected row matches the inspector, and that a keyboard user can recover from a validation error and cancel reset. The panel keeps its simulation label visible. Browser timings are specific to the simulated queue.
