# Prompt for Hercules: driver module and outbound weighbills

Paste everything between the lines into Hercules. Add the people (drivers, site owners) yourself in the admin afterwards; don't put phone numbers in this prompt.

---

Build a driver module for the Wira Kitar WhatsApp bot and dashboard. Drivers take a site's recyclables to a downstream recycling centre, which weighs them again and gives a paper weighbill (receipt). Drivers photograph the weighbill and send it to the bot. The dashboard records it as an outbound sale, and a copy goes to the site owner. Keep everything that already works (collector onboarding, QR, commands, scanning, AI replies) unchanged.

PART 1. PEOPLE AND ROLES
1. One person = one record = one WhatsApp number. A person can hold one or more roles: collector, driver, site_owner.
2. New table site_contact: person_id, site_id, role (driver | site_owner), active, added_by, added_at, opted_in_at (site owners only).
3. Admin page "Site contacts" per site: add or remove drivers and site owners by name and phone number. Adding a role to a number that already belongs to a collector links to that same person; never create a second record.
4. A collector who becomes a driver keeps their COL ID, QR, consent records and history unchanged. Drivers who are not collectors get no COL ID and no collector onboarding.
5. Show a "Collector + driver" badge on anyone holding both roles, everywhere their name appears in admin.

PART 2. DRIVER AND SITE OWNER NOTICE
1. The first time a driver or site owner messages the bot after being added, send a short notice in their language (BM default, EN available, same language picker as collectors): "You have been added as a [driver / site owner] for [site name] on Wira Kitar. We keep your name, phone number, the weighbill photos you send or receive, and their details, to record where recycled material goes. Photos are seen only by Klean admins and the site owner. Privacy policy: wirakitar.com/privacy" with buttons [Faham / Understood].
2. Record the acknowledgement time. Until it is acknowledged, BIL replies with the notice first.
3. A site owner opts in to weighbill messages by sending SITE (or tapping [Faham] on the notice). Record opted_in_at. Only opted-in site owners receive forwarded weighbills.

PART 3. MESSAGE ROUTING
1. Collector commands (DAFTAR, KOD, HILANG, REKOD, ADUAN, BERHENTI, BANTUAN) work exactly as now for anyone with the collector role.
2. BIL from someone with an active driver role always starts the weighbill flow (Part 4). BIL from anyone else gets: "This command is for registered drivers. Ask your site owner or Wira Kitar to add you."
3. An image with no command:
   - from someone with the driver role: ask "Adakah ini bil timbang? / Is this a weighbill?" [Ya / Yes] [Tidak / No]. Yes starts Part 4 with that image; No sends it to the normal question inbox (soalan).
   - from anyone else: treat as a normal message (soalan / AI replies), as now.
4. A driver linked to more than one site: after BIL, ask which site (WhatsApp list).
5. BANTUAN for a driver also lists: "BIL – hantar gambar bil timbang / send a weighbill photo".

PART 4. WEIGHBILL FLOW (DRIVER)
1. After BIL: "Hantar gambar bil timbang. Boleh hantar sehingga 3 gambar. / Send a photo of the weighbill. You can send up to 3 photos." Wait up to 10 minutes for 1–3 images, then continue; a "Selesai / Done" button continues straight away.
2. Create an outbound_sale draft: site_id, driver_person_id, images (stored permanently, original files, never altered), received_at, status = "processing".
3. Read the images with Claude vision (ANTHROPIC_API_KEY, the same model as AI replies). Extract as JSON: buyer_name (recycling centre), receipt_number, receipt_date, vehicle_plate (if shown), lines [material, kg, price_per_kg, amount], total_kg, total_amount, and a confidence for each field. Never guess: missing or unreadable fields are null.
4. Reply to the driver with the summary, for example: "Bil timbang [site]: [buyer], [date], jumlah [total_kg] kg, RM [total_amount]. Betul? / Correct?" [Betul / Correct] [Salah / Wrong].
   - Correct: status = "confirmed by driver".
   - Wrong, or any key field null or low confidence: status = "needs review". Tell the driver: "Terima kasih. Pasukan Wira Kitar akan semak. / Thank you. The Wira Kitar team will check it."
5. Acknowledge every weighbill, even if extraction fails: the photos are always saved.
6. Duplicate check: if the same receipt_number and buyer already exist for that site, or the image hash matches an earlier upload, mark "possible duplicate" and tell the driver it has already been received.

PART 5. FORWARD TO THE SITE OWNER
1. When a weighbill reaches "confirmed by driver" or "needs review", send it to every opted-in site owner for that site.
2. Use a Meta-approved template named weighbill_notice, created in WhatsApp Manager in BM and EN:
   - Header: image (the first weighbill photo).
   - Body (BM): "Bil timbang baharu untuk {{1}}: {{2}}, {{3}} kg, RM {{4}}. Dihantar oleh {{5}}."
   - Body (EN): "New weighbill for {{1}}: {{2}}, {{3}} kg, RM {{4}}. Sent by {{5}}."
   - {{1}} site name, {{2}} receipt date, {{3}} total kg, {{4}} total amount, {{5}} driver's first name. Use "–" for unknown values.
   - Category: Utility.
3. If there are extra photos and the site owner is within the 24-hour window, send them as normal image messages after the template.
4. Log each send with its WhatsApp message id and delivery status (sent, delivered, read, failed). Show failures on the admin page.
5. If the template is not approved yet, queue the forwards and send them once it is approved.

PART 6. DASHBOARD
1. "Outbound sales" page per site, newest first: photo thumbnails (click to enlarge), buyer, receipt number, date, total kg, total amount, driver, status, received time.
2. Review screen for "needs review" and "possible duplicate": the photo beside editable extracted fields. Saving records who changed what and when (keep the original extracted values). Statuses: confirmed by driver, needs review, reviewed, possible duplicate, rejected (with reason).
3. Weekly mass balance per site, by material: kg bought from collectors (inbound, from scale captures) vs kg sold (outbound weighbills), with the difference in kg and %. Highlight a difference of more than [10]% in amber. Unmatched materials go in an "Other" row.
4. Monthly review report: people holding both collector and driver roles, with their inbound kg as collectors and the outbound weighbills they uploaded as drivers, alongside the site's mass balance.
5. Export the outbound sales and mass balance to Excel and PDF.

PART 7. RULES
1. Outbound weighbills never earn a fee share and never count as collector purchases or as verified kg for producers on their own. Verified kg still come only from scale-captured inbound purchases.
2. A collector can never record their own inbound purchase: weigh-ins still need centre staff to scan the QR.
3. Weighbill photos may show names, IC numbers or plates: visible only to Klean admins and that site's owners, never to other sites or producers, never sent to the AI-replies chat history.
4. Anchoring: include in the nightly Hedera batch, for each weighbill, the SHA-256 of each image plus its receipt_number, total_kg and status. No names, phone numbers or plates on chain. Review edits are anchored as new correction records, never by changing the old one.

PART 8. TEST
1. In admin, add me as a driver for site C003 (I'm already collector COL-0031) and add a test site owner.
2. Check my COL ID and QR are unchanged and the "Collector + driver" badge shows.
3. Send KOD: I get my QR as before.
4. Send BIL plus a photo of an old receipt: I get the summary and buttons, and it appears on the Outbound sales page.
5. Send a photo with no command: I'm asked whether it's a weighbill.
6. The site owner receives the weighbill_notice with the image.
7. Send the same photo again: it's flagged as a possible duplicate.
8. A number that isn't a driver sends BIL: it gets the "for registered drivers" reply.
