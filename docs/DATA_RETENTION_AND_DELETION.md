# WASTI NEXUS data retention, export and deletion policy

**Policy version:** 1.0  
**Last reviewed:** 2026-12-13

This document describes the current app and gateway behavior. It is not a promise that every Android vendor, cloud provider, Git hosting service or backup copy can be erased immediately.

## Core rules

- NEXUS does not apply a time-based expiry to chat history, personal notes or encrypted memory snapshots.
- Local data is processed on-device unless the user explicitly selects an online mode, approves an online tool/file-sharing action, or manually syncs an encrypted memory snapshot.
- Encrypted memory snapshots are not model training. Saved personal notes are retrieval memory, not model-weight updates.
- The document knowledge index is local-only and is not included in the portable memory snapshot.

## Data inventory

| Data | Storage and protection | Current retention | User deletion/export |
|---|---|---|---|
| Conversation history | App-private file, AES-256-GCM with Android Keystore; not automatically cloud-synced | No time expiry; retained until user deletes a session or app data is removed | Delete individual sessions in chat history; export a conversation to Markdown; manual encrypted snapshot export/sync |
| Personal memory notes | App-private encrypted store, AES-GCM with Android Keystore | Maximum 100 notes, up to 2,000 characters each; no time expiry | Delete individual notes or clear the store in Personal Memory settings; included in v1.1 encrypted snapshots only when user explicitly saves/syncs |
| Device-action audit | App-private AES-GCM encrypted store | Last 200 action labels/outcomes; oldest entries roll off when the cap is exceeded | Clear audit from the Security Action Audit screen; no sensitive screen, notification, contact or file contents are stored |
| Document knowledge index | Encrypted file in Android `noBackupFilesDir`, AES-256-GCM with Android Keystore | No time expiry; incremental refresh on the next explicit scan; changed files are invalidated and missing files are pruned after a complete scan | No full-index export or cross-device restore; remove app data to remove the index, then grant access and rescan to rebuild |
| Local encrypted memory snapshots | App-private `filesDir/memory/snapshots`; PBKDF2-HMAC-SHA256 (600,000 iterations) + AES-256-GCM | No time expiry; each manual save creates a new snapshot | Delete the latest local snapshot from Memory settings; repeat to remove older snapshots; encrypted snapshot content can be moved/restored only with its recovery passphrase |
| Remote encrypted memory snapshots | GitHub repository path configured by the owner; ciphertext is encrypted before upload | No time expiry or automatic pruning | Delete the latest remote snapshot from Memory settings; repeat to remove older snapshots. Deletion commits a file removal but Git history, forks, caches or previously downloaded copies may retain ciphertext |
| GGUF model files | Shared `Documents/WASTI-NEXUS-Models` storage | Remain after app uninstall by design | Delete selected files using Android File Manager; optional Google Drive archive copies must be deleted separately |

## Export and backup

- Individual conversations can be exported as Markdown.
- Memory snapshots contain up to the last 30 conversation turns and up to 100 personal-memory notes. They are encrypted with the user-selected recovery passphrase before local save or remote sync.
- The recovery passphrase is never uploaded. Losing it makes the encrypted snapshot unrecoverable.
- The document index is not part of memory snapshots. After reinstall or on another device, grant the required file access and run a fresh scan.
- A GitHub snapshot is stored in a public repository in encrypted form. Snapshot identifiers, filenames, timestamps and repository metadata are visible even though the conversation/note payload is ciphertext.

## Deletion limits and caveats

- Deleting a chat session, note, audit or snapshot removes it from the active NEXUS store. It does not erase screenshots, exported Markdown, files previously shared with another app/model, Git commit history, forks, provider logs or copies that another person downloaded.
- Deleting the latest snapshot removes only that snapshot. Repeat the operation to remove earlier snapshots.
- Removing app data or uninstalling the app removes app-private chat, notes, audit, local snapshots and the local document index. Shared model files in Documents and external Google Drive/GitHub copies are separate and remain until deleted separately.
- Android Keystore keys are device-bound. A reset, reinstall or OS/vendor action that invalidates a key can make remaining encrypted local files unreadable; keep a verified passphrase-protected export before device migration.
- No continuous background indexing or automatic cloud sync is performed by the document index.

## Operational review

Before customer deployment, the owner must set and publish any additional legal retention periods, customer-specific deletion SLAs, support escalation contacts and jurisdiction-specific privacy notices. Current tenant isolation, live provider configuration, hosted inference tests and physical-device acceptance remain separate release gates.
