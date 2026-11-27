# My Share

Local Wi-Fi file sharing between Windows 11 and Android 8+.

## Product contract
- Automatic LAN discovery; manual approval before pairing.
- Bidirectional transfer of arbitrary files up to 2 GB.
- No cloud, account, QR code, or internet dependency at runtime.
- Windows setup.exe and Android APK are separate deliverables.

## Protocol
Discovery: UDP multicast 239.255.77.77:47777, UTF-8 JSON `{version:1,id,name,port}`. Announce every 2 seconds. TCP control: HTTP JSON pairing request, explicit receiver approval, random session token. Transfer: authenticated streaming HTTP PUT, SHA-256 integrity, 2 GiB limit, sanitized filename, temporary file then atomic rename. Reject unpaired transfers.

## Status
Repository initialized. Implementation and build workflows are not yet verified.
