# iVUE Tiviate backup app — preview 1

This branch builds the independent Tiviate app using the existing iVUE preview Worker. It does not change the TiviBro repository, deployed Worker, provider server, or Tiviate's player source. The original Tiviate license and attribution remain.

- Xtream Codes continues to work through the original screens; Code Management is a new entry on Welcome and Settings > Playlists.
- An activation code registers a distinct installation named iVUE Tiviate. The existing server enforces its account's device limit. A code redeemed by this build counts as its own registered installation, not as a slot transfer.
- A device token is encrypted using Android Keystore. The account endpoint furnishes its Xtream playlist; the original Tiviate repository saves and loads it. The app checks the account at startup and once per minute while its root is alive. Explicit denial clears the matching managed playlist, not other manual playlists. Temporary connection errors do not clear local access.
- The existing playlist sync reports the managed revision after success. No TiviBro-specific settings, editor, ticker, or player changes are applied.
- The app has a separate package and internal upstream update checks are disabled. The branch is a debug preview, not a production release.
- Important limitation: Tiviate's existing backup/sync/export and playlist editing features are not yet adapted for managed playlists; they may copy provider credentials, and explicit removal is limited to the matching imported row. Only use a disposable test account until this workflow is designed and verified. Manual login does not grant iVUE control over an unmanaged playlist. Do not distribute to customers yet.
- Test: manual Xtream login and normal playback; management login and a valid configured test account; limit/invalid/used-code response; exit and reopen; assigned playlist/server change; removal; transient outage; both apps' shared device counts. User settings should stay accessible. Fire TV/Android TV hardware validation is required.
