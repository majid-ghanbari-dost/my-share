# My Share

Lightweight, local Wi-Fi file transfer between Windows 11 and Android 8.0+.

## What it does
- Automatically discovers other My Share devices on the same local Wi-Fi.
- The receiving device must manually approve every incoming connection.
- Sends and receives files in both directions, up to 2 GiB per file.
- Uses direct LAN sockets only; no account, cloud, QR code, or internet service is used at runtime.
- Windows installer and Android APK are built as separate downloads.

## How to use
1. Connect both devices to the same Wi-Fi network.
2. Open My Share on both devices.
3. Wait for the other device to appear.
4. On the sending device, select the receiving device and choose a file.
5. On the receiving device, approve the connection; the file is saved automatically in `Downloads/MyShare`.
6. Use **Open received files** in the app to browse and open any file previously received.

## Network
- UDP multicast discovery: 239.255.77.77:47777 (announcement every 2 seconds).
- TCP transfer: port 47778.
- Incoming transfer is not accepted until the receiver confirms it.
- File names are reduced to a safe file name on Windows; file content is streamed, not loaded fully into memory.
- SHA-256 is checked by the receiving device after transfer.

Both devices must be on a Wi-Fi network that permits local device-to-device traffic. Guest Wi-Fi and access-point client isolation can block discovery or transfers.

## Build outputs
GitHub Actions builds:
- `windows-setup`: Windows x64 `setup.exe` (self-contained).
- `android-apk`: Android debug APK (installable by sideloading).

Received files are stored in `Downloads/MyShare` on Windows and `Download/MyShare` on Android. Android 8–9 requires the legacy storage permission for this public folder; Android 10 and newer use scoped MediaStore access without broad storage permission.

Open the latest successful workflow run under Actions and download the corresponding artifact.

## Verification status
CI compilation and packaging are checked by GitHub Actions. Real-world transfer between a Windows PC and a physical Android device still requires a device test; a successful build alone does not prove that every router and Android vendor handles multicast identically.
