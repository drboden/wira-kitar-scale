mode build

Build a TABLET KIOSK mode for the Wira Kitar centre dashboard. A wall-mounted Android tablet (landscape, about 1280×800) runs our "Wira Kitar Scale" Android app, which opens this dashboard full-screen and already sends scale readings (window.KleanScale, events klean-scale / klean-scale-status). Reuse everything that exists (collectors, QR IDs, purchases/visits, scale capture with raw proof, the WhatsApp bot, receipts, anchoring). Check the current code first and tell me briefly what you reused. Keep the existing desktop dashboard unchanged.

DESIGN
Big, simple touch UI for staff with little computer experience: Bahasa Malaysia first with a small English line under each label, Wira Kitar green (#066839 bars and main buttons, #1FA63D accents, #F4F6F3 background, white cards), Poppins headings, Montserrat text, buttons at least 64 px high, no small links, no scrolling on the main screens.

PART 1. KIOSK PAGES (route /wira-kitar/kiosk, staff login, one centre per tablet)
1. Top bar on every page: "Wira Kitar", centre code and name, and three status pills: Timbang (scale connected), Kamera (overhead camera connected, from window.KleanCamera), Dalam talian (online). Red pill + short message when one is down.
2. Home: a huge "Timbang Baharu / New weighing" button; today's visits and kg; a "Menunggu / Waiting" list of collectors who checked in on WhatsApp in the last 60 minutes (initials avatar, name, COL ID or "Baharu / New today", minutes ago). Tapping a waiting collector goes straight to Confirm.
3. Check in: the tablet front camera scans the collector's Wira Kitar QR (reuse the existing QR scan and signature check), plus the waiting list, plus "Taip ID / Enter ID by hand" (typed IDs are flagged for review as now).
4. Confirm: collector photo (or initials), name, COL ID, consent version, language, member since and visit count. Buttons "Betul / Correct" and "Bukan / Not them". If the collector has no photo, offer "Ambil gambar / Take photo" with the front camera, only after asking "Collector agrees to a photo?".
5. Weigh a bag: left, the overhead camera live view (Part 3); right, the live weight in large digits with a Stabil / Settling pill, a material grid (PET plastik, HDPE, Tin aluminium, Kotak air (UBC), Kadbod, Lain-lain; use the centre's existing material list if there is one), and one big "Timbang / Measure" button. Measure is enabled only when the reading is stable, above the minimum capture weight and a material is picked. On Measure: capture the scale reading (existing capture rules and raw proof) AND take a photo through window.KleanCamera at the same moment; save both on the bag line. If the camera is not available, the bag can still be saved but is flagged "no photo" for review.
6. Bags so far: each bag with photo thumbnail, material, kg and time; running total; tap a bag to remove it before Finish (reason required, kept in the audit log); "+ Beg seterusnya / Next bag" and "Selesai / Finish".
7. Finish: totals by material, ticks for "receipt sent to WhatsApp" and "saved to dashboard", "Kembali ke Utama / Home" and an automatic return to Home after 15 seconds.
8. Idle: after 2 minutes without a touch mid-visit, ask "Masih di sini? / Still here?"; after 5 more minutes, save the visit as unfinished (not lost) and return Home.

PART 2. WALL QR CHECK-IN (WhatsApp)
1. Each centre gets a printable A4 poster (BM/EN) with a wa.me QR for the production number 60185744239 and the text "C003" (the centre code) pre-filled. Add "Print check-in poster" on the centre admin page.
2. When the bot receives a message that is exactly a centre code (or "Daftar masuk C003" / "Check in C003"):
   - a registered, active collector is checked in at that centre: reply "Selamat datang semula, {name}! Anda sudah daftar masuk di {centre}. Sila ke kaunter timbang." (+ English line) and add them to that centre's waiting list;
   - an unknown number goes through the normal onboarding first, with the centre as the referring centre, then is checked in automatically when onboarding finishes;
   - a collector who has not accepted the current notice version re-consents first.
3. Check-ins expire after 60 minutes or when their visit is finished.

PART 3. OVERHEAD CAMERA BRIDGE (implemented by the Android app; you only call it)
The app adds window.KleanCamera (absent in normal browsers):
- KleanCamera.isAvailable() → boolean; KleanCamera.getStatus() → JSON string {connected, name, width, height}.
- KleanCamera.showPreview(x, y, w, h) shows the live camera as a native view over the page at that CSS-pixel rectangle (relative to the viewport); KleanCamera.hidePreview() removes it. Call showPreview with the bounding box of the preview area when the Weigh page shows and on resize; call hidePreview when leaving it or opening any dialog over it.
- KleanCamera.capture(requestId) takes a still. The app then fires window event "klean-camera-photo" with detail {requestId, ok, error?, mime:"image/jpeg", dataBase64, width, height, takenAt (ISO UTC), sha256 (hex of the JPEG bytes), cameraName}.
- Event "klean-camera-status" with {connected, name} when the camera is plugged in or out.
In a normal laptop browser, fall back to navigator.mediaDevices.getUserMedia with a camera chosen in kiosk settings (the USB webcam), drawing a frame to a canvas for the photo, so the kiosk also works on a laptop.

PART 4. BAG PHOTO STORAGE AND PROOF
1. Store each bag photo permanently in file storage on its bag line: photoUrl, photoSha256 (recompute on the server from the uploaded bytes and reject a mismatch with the app's sha256), takenAt, cameraName, and the time difference between the photo and the scale capture (flag for review if more than 3 seconds).
2. Add photo_sha256 to the bag's anchor record ONLY for bags captured with a photo, as a new optional field after the existing ones, so bags without a photo keep exactly the same record as today. Tell me the exact field name and position so I can update the anchoring job.
3. Photos are visible to admins and that centre's staff and owner; producers see counts only ("bags with photo: 98%"), never the photos.
4. Dashboard: show the photo on each bag line in visit details, and a "photo coverage" figure per centre per week.

PART 5. RECEIPT
On Finish, send the collector a WhatsApp receipt: centre, date and time, each material and kg, total kg, fee share (RM, or leave the line out if not set), visit reference, and "Hantar REKOD untuk jumlah bulan ini". If the collector messaged the bot in the last 24 hours, send it as a normal message (free). Otherwise use an approved template "visit_receipt" (Utility, BM and EN; body: centre, date, total kg, visit reference). Queue it until the template is approved, and log delivery status.

PART 6. TEST
Tell me what you could not do, and what I must do by hand (template in WhatsApp Manager, poster printing, any settings). I will test with the tablet once the Android app update is installed.
