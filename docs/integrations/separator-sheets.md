# Stacks: separator sheets, two sides and continuous scanning

How OpenScanner takes a pile of paper (M1 phase 1.16).

## Separator sheets

Slip a separator sheet between the documents of a stack. When the scan is finished the sheets are thrown away and each run
of pages between them becomes a document of its own. **Settings > Scanning > Separator sheet** makes a page to print (an A4
PDF, handed to the share sheet).

A page is a separator when any of these is true:

| Mark | What it is |
|---|---|
| QR code `OS:SEP` | The code on the sheet OpenScanner prints. `OS:SEP:` followed by anything (who printed it) is also accepted. |
| Patch bars | Three solid black bars across the middle of the page near its top, each as thick as the gap between them. This is OpenScanner's own pattern, drawn on the sheet it prints; it is **not** the Kodak patch code a copier or feeder prints, and sheets made for another system are not read. |

Other codes on a page are read too:

| Code | Effect |
|---|---|
| `ASN` and a number (`ASN00123`) | Becomes the document's **serial number**, shown in its details. On a separator it is for the document that follows; on any other page it is for the document the page is in. The first one wins. |
| Any other code | Kept as the document's **barcode**, available as `{barcode}` in a file name (`{asn}` too). The first one wins. |

Splitting is on by default and can be turned off in Settings > Scanning. Two separators in a row, or one at the start or end,
do not make an empty document. A stack with no separator finishes as one document. The camera reads each page of the session
once, when the person presses Done, from the page the camera found in the picture; a page that cannot be read is an ordinary
page.

Not done: a sheet of ASN stickers to print, and patch codes in any other system's pattern.

## Two sides

The **Two sides** chip puts the camera in two passes. Take the fronts, press **Now the backs**, turn the stack over, take the
backs. Pressing Done puts the pages in order (front 1, back 1, front 2, back 2...) on the assumption that the stack was turned
over whole, so the backs came last sheet first. Backs with almost nothing printed on them (under 0.3% of the page at or near
black) are taken out, and a message offers to put them back; **Settings > Scanning > Drop blank backs** turns that off. A front
is never dropped.

If the passes differ in length, nothing is lost: a front with no back stays where it is in order, and a back with no front
follows the pairs.

## Continuous mode

The **Continuous** chip (and **Settings > Scanning > Continuous mode**) replaces the auto-capture window for stacks. Once a page is
steady the camera waits for the sharpest moment, which is the first frame that is no sharper than the one before, and takes it.
A page that looks like one of the last five taken (a 64-bit difference hash within 6 bits) is skipped, and the prompt says so;
take the page away and show the next.
