# Android release smoke test

Use two authorized test accounts with the website open on the second device.

1. Install the preview and sign in with an existing Evenly account. Open an owned group, generate its QR, copy the link, and share the QR image to an app of your choice.
2. On another Android device, open **Join / scan QR → Scan invite QR** in Evenly. Deny permission once and verify the paste fallback. Grant camera access, scan in normal and low light with the torch, and verify framing in portrait. Try a non-Evenly code and verify it cannot launch a page or join a group. Test a share image on a second display and confirm only the intended invite joins.
3. Open the same group’s chat on Android and the website. Send text and emoji in both directions without refreshing. Verify unread state and receipts, including reading while scrolled up. Verify drafts survive foreground polling and a temporary network failure.
4. Use two accounts to verify delete-for-me, sender unsend with a tombstone, and clear-for-me. Confirm new messages still arrive after clearing. If uploading an attachment, verify it crosses platforms and can be saved by a member.
5. Go back to the ledger, background the app, and re-open it. Verify the scanner does not leave the camera running, the chat resumes normally, and the keyboard does not overlap the composer.
