# MT Internet Bridge — mesh implementation status

## Current transport

The Android multi-hop virtual-IP layer uses UstadMobile/Meshrabiya, pinned in the repository. It provides Wi-Fi Direct / local-only-hotspot links and TCP/UDP virtual routing. Sender and Receiver run foreground mesh services and share/join a `meshrabiya://` invitation.

The Android permission `WAKE_LOCK` is required by the mesh library and is declared in both application manifests. Without it, the library throws a SecurityException before mesh startup.

## Bluetooth limitation

The pinned Meshrabiya revision exposes Bluetooth device-name metadata in its invitation model, but its AndroidVirtualNode does not establish a Bluetooth data-plane neighbor or route virtual IP packets over Bluetooth. The Bluetooth helper in that revision is only a skeleton. Therefore this build must not claim Bluetooth Internet sharing or Bluetooth mesh relaying. Implementing that requires a separate authenticated Bluetooth transport (for example, BLE discovery plus a classic Bluetooth or BLE-L2CAP data channel), socket adapters, routing integration, and physical-device tests. Wi-Fi is the only implemented mesh data transport.

## Security / password links

Raw Meshrabiya invitations contain connection configuration and must be shared only with trusted peers. A password prompt alone is not encryption or authentication at the mesh transport layer. Password-protected invitations need authenticated encryption and key derivation, with the Receiver verifying/decrypting before connecting. Do not embed a reusable plaintext password in a public URL or claim that a UI-only password gate secures the radio link.

## Current limitations

- This is the multi-hop radio/virtual-IP layer only; Sender internet gateway forwarding is not implemented.
- Receiver VPN TUN forwarding is not implemented.
- The current join path is Wi-Fi invitation based; no automatic secure Bluetooth fallback exists.
- International reach requires a continuous chain of powered compatible relay devices or external gateways.
- Physical testing is required for Wi-Fi station + hotspot concurrency and background operation on the Samsung A04e.
