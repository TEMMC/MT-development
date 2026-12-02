# MT Internet Bridge — mesh implementation status

## Architecture selected

The Android multi-hop data plane is based on UstadMobile/Meshrabiya, pinned to the published 0.1d11-snapshot artifact. It creates virtual IP addresses and routes TCP/UDP sockets across connected Wi-Fi Direct / local-only-hotspot hops. It does not require Google Play Services.

The Sender and Receiver each run a foreground mesh service. The Sender starts a hotspot and publishes a meshrabiya:// invitation. The Receiver can join using that invitation, then participates as another mesh node. Mesh originator messages populate a reachable-node list, and the routing library forwards traffic over known next hops.

## Automatic background relaying

The service uses Android's connected-device foreground-service type and a persistent low-importance notification. It is started by the user from the app. Android permission prompts and foreground notifications remain visible by design. OEM battery management, Wi-Fi concurrency and Android background policy can still suspend radio operation.

## Important limits

- This implementation supplies the multi-hop radio/virtual-IP layer only.
- It does not yet expose the Sender's mobile-data/Wi-Fi uplink as a SOCKS5 gateway.
- The Receiver VPN service remains a consent placeholder; no TUN-to-SOCKS path is active yet.
- The current first-hop join is by sharing/pasting a Meshrabiya invitation. Once joined, nodes advertised through the mesh are visible by virtual IP.
- International delivery is possible only where a continuous chain of compatible, powered relay devices or external radio gateways exists. No software can create a physical radio link across an empty geographic gap.

## Next required integration

1. Sender SOCKS5 gateway with TCP CONNECT and UDP ASSOCIATE, bound to the Sender's upstream Android network.
2. Receiver local SOCKS5 bridge that uses Meshrabiya's virtual TCP/UDP sockets to reach the selected Sender.
3. Integrate the MIT-licensed hev-socks5-tunnel Android AAR with checksum verification, then hand its TUN file descriptor to the native engine.
4. Authenticate Sender selection and gateway access; encrypt the relay path; add rate limits and user-visible sharing controls.
5. Validate multi-hop routes and full TCP/UDP internet traffic on physical Android devices.

A successful APK build is not proof of a working international deployment. Physical multi-device testing is mandatory.
