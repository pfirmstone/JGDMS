# Agent Context: SPIFFE Discovery Format Provider

**Task:** Implement `net.jini.discovery.spiffe.SHA256withECDSA` and
`net.jini.discovery.spiffe.SHA512withECDSA` — two new SPIFFE-native multicast
discovery format providers — and the DER unicast discovery response format for
JGDMS/DirtyChai, enabling SPIFFE-attested embedded devices to participate as
Jini Lookup Services.

**Status:** Design complete (JGDMS-STD-006 v0.5-DRAFT §7.7.7–7.7.8). Implementation
not started.

**Version:** 1.4 — `KEY_ALGORITHM_OID` corrected to `id-ecPublicKey`
(`1.2.840.10045.2.1`) — the existing x500 formats use signature algorithm OIDs
where key algorithm OIDs are required by `X509CertSelector.setSubjectPublicKeyAlgID()`;
this is a latent bug in the existing formats. New §8.4 documents the OID namespace
distinction. §10 item 4 promoted to a pre-implementation blocker. §15.5 cascade
changes table updated.

**Correction, 2026-11-29 (RL-JGDMS-0255, freeze decision 20, option (b)).** The signer's
leaf certificate does **not** travel in the multicast announcement. The announcement
carries a **certificate reference**: the digest of the signer's DER-encoded leaf
certificate (`signerCertRef` in STD-006 §7.7.7). The verifier fetches the certificate over
an authenticated connection, checks that its digest equals the reference, and discards the
announcement otherwise. §2.1, §3, §5, §5.1, §5.2, §5.3, §8.5, §9 (table rows 2c and 2d)
and §10 item 6 below are corrected to say so. The multicast **request** is not corrected:
it still carries the certificate (whether it moves to a reference is not ruled, STD-006
§10, item 23(b)), so the request-path instructions are kept in §5.1, §5.3 and §8.5 and
marked "(request path; pending STD-006 §10 item 23(b))". How the certificate is fetched is
not defined yet (STD-006 §10, item 23), so the code samples below are not complete for that
step. STD-006 §7.7.7 is the authority; where this document differs from it, STD-006 is
right.

**Prepared from:** Extended architectural discussion with Peter Firmstone,
session context `Discussion_with_Claude_about_Subjects_Access_Control_Architecture
_and_DER_JERI_AtomicSerial.txt`.

---

## 1. Background and Motivation

JGDMS uses the Jini discovery protocol for service discovery. The existing multicast
discovery formats (`net.jini.discovery.x500.SHA256withDSA`,
`net.jini.discovery.x500.SHA256withRSA`, `net.jini.discovery.x500.SHA512withECDSA`)
all use a static trust-store model: the verifier looks up the signer's leaf
certificate in a local trust store. SPIFFE SVIDs rotate hourly, making leaf-cert
pinning impractical. SPIFFE deployments also benefit from distinct, clearly-named
format providers that signal their CA-chain trust model.

Two new formats are required:

| Format name | Signature algorithm | Target curve | Use case |
|---|---|---|---|
| `net.jini.discovery.spiffe.SHA256withECDSA` | SHA-256withECDSA | P-256 | Embedded sidecar Registrars; SPIFFE SVIDs with P-256 keys |
| `net.jini.discovery.spiffe.SHA512withECDSA` | SHA-512withECDSA | P-384 | Server-grade JVM Registrars; SPIFFE SVIDs with P-384 keys |

**Deployment matrix — compile and runtime environments:**

| Mode | JVM | SecurityManager | SPIFFE credentials | Notes |
|---|---|---|---|---|
| Developer service testing | Standard OpenJDK | No | None — plain TCP | Basic functionality only; no auth |
| QA harness | DirtyChai | Yes | PEM files via `SpiffeCredentialManager.FileSvidSource` OR mock SPIRE server (Phase 4) | Full security model tested |
| Production | DirtyChai | Yes | Live SPIRE Workload API via `SpiffeCredentialManager` | |

JGDMS compiles on standard JDK. All new code must compile without DirtyChai-specific
types. DirtyChai-specific behaviour is accessed at runtime via the
`org.apache.river.api.security` split package (§15) or service-loader substitution.
(`Constants.java`, `Client.java`, `Server.java`) is the structural template for
package layout, OSGi annotations, and the `X500Client`/`X500Server` delegation
pattern. It is **not** extended, modified, or used as a base class. The SPIFFE
formats extend `SpiffeX500Provider` (new), which overrides the trust model entirely.

**Why two formats share the same infrastructure but have different format names:**
The `net.jini.discovery.spiffe.*` namespace signals the CA-chain trust model to
operators configuring `Discovery.getProtocol2()`. Clients and servers negotiate
format by name; a node that only understands trust-store verification must not
accidentally accept a packet whose signature was intended for CA-chain validation
(and vice versa, since the packet structure differs — see §5.1).

**Known issue in the reference implementation** (`x500.SHA512withECDSA`):
- `KEY_ALGORITHM = "ECDSA"` — standard Java `ECPrivateKey.getAlgorithm()` returns
  `"EC"`, not `"ECDSA"`. This may cause `getPrivateCredentials()` to find no
  credentials for SPIFFE SVIDs. **The SPIFFE implementations use `"EC"` and must
  verify this works against DirtyChai's credential model (§8.2).**
- `KEY_ALGORITHM_OID = "1.2.840.10045.4.3.4"` — this is the `ecdsa-with-SHA512`
  signature OID, not the `ecPublicKey` key OID (`1.2.840.10045.2.1`). Both existing
  x500 formats (DSA and ECDSA) follow this signature-OID pattern, so it is
  apparently intentional in `X500Provider`. Do not "fix" it — replicate the pattern.
- `Server.java` Javadoc says "SHA1withDSA" — copy-paste error; not relevant to the
  SPIFFE implementation.
- `MAX_SIGNATURE_LEN = 128` covers P-384 (max 104 bytes) but not P-521 (max 139
  bytes). SPIFFE SVIDs typically use P-256 or P-384. **See §4.1 for correct values.**

---

## 2. Key Design Decisions (do not relitigate)

### 2.1 CA-based trust, not leaf-cert pinning

`X500Provider.getCertificate(p)` currently searches a static trust store for a
certificate matching the given `X500Principal`. For SPIFFE this is wrong: the SVID
leaf cert rotates hourly and clients cannot maintain a current copy. The correct
model is:

- The **trust anchor** is the SPIRE CA certificate (`X509Certificate[]` trust bundle
  from `SpiffeCredentialManager`).
- Verification is PKIX chain validation against the CA cert, not direct lookup of
  the leaf cert.
- The verifier therefore needs the signer's leaf certificate to validate the chain.
  The certificate does **not** travel in the multicast packet (RL-JGDMS-0255). The
  packet carries a certificate reference, the digest of the leaf certificate, and the
  verifier fetches the certificate over an authenticated connection.

This means the multicast packet format for the SHA256withECDSA format is slightly
different from DSA/RSA: it includes the certificate reference alongside the
X500Principal name and signature. The verifier fetches the certificate, checks that
its digest equals the reference (and discards the announcement if it does not),
then validates the chain against the SPIRE trust bundle. **See §5.1 for the updated
packet structure.**

### 2.2 SVID rotation has no impact when trust is CA-based

When `SpiffeCredentialManager` rotates the SVID:
- **Signing side**: `getPrivateCredentials()` reads the current `X500PrivateCredential`
  from the WorkerSubject — it always has the current key. No change needed.
- **Verification side**: The verifier checks the signer's leaf cert against the SPIRE
  CA cert. As long as the CA cert is stable (it is — SPIRE CAs rotate on the order
  of months, not hours), verification works transparently across SVID rotations.

The `SvidRotationListener` mechanism (already used by `SpiffePolicyFile`) can be
reused to notify the discovery provider when the trust bundle itself changes (rare).

### 2.3 The cert-grant mechanism is removed

`EndpointBasedServer.writeClassAnnotationCerts` and
`EndpointBasedClient.readAnnotationCertsGrantPerm` are the in-band cert-grant
mechanism used to establish proxy JAR trust during unicast discovery. This mechanism
is deprecated along with codebase annotations (§8 of STD-006). Do NOT port it to
the new DER format. Proxy trust is established via the normal
`VerdictRegistry` + `DigestGrant` + `LoadClassPermission` path.

### 2.4 ProxyDescriptor replaces the serialized proxy

The unicast response in the DER format carries a `ProxyDescriptor` (STD-006 §7.7.4)
instead of a Java-serialized `ServiceRegistrar` proxy. The two CHOICE arms are:
- `JeriEndpointRecord` — the device speaks JERI DER natively (give clients a JERI
  stub endpoint directly).
- `ServiceSpecRecord` — the device speaks another protocol; a proxy factory generates
  the JAR.

For the initial embedded sidecar Registrar use case, `JeriEndpointRecord` is
expected. The proxy factory path is deferred.

### 2.5 SPIFFE Subject DN — critical deployment requirement

The X500 multicast protocol identifies signers by their `X500Principal` (the Subject
DN of the certificate). SPIFFE SVIDs MAY have an empty Subject DN (the SPIFFE ID is
in the URI SAN, not the Subject DN). If the Subject DN is empty, `X500Principal`
identification breaks.

**Deployment requirement**: SPIRE registration entries for embedded Registrars (and
all JVM Registrars using this format) MUST be configured to include a non-empty
Subject DN in issued SVIDs. The recommended form is `CN=<spiffe-id-path-component>`,
e.g. `CN=lookup` for `spiffe://jgdms.example.org/host/lookup`.

This must be documented in the Registrar deployment guide. An implementation-side
guard should log a clear error (not a cryptic NPE) if `getSubjectX500Principal()`
returns an empty DN.

---

## 3. Repository Structure

The discovery providers live in `jgdms-discovery-providers`. The relevant existing
packages and their locations:

```
jgdms-discovery-providers/src/main/java/
  org/apache/river/discovery/
    internal/
      BaseProvider.java          — base; getFormatName()
      EndpointBasedProvider.java — abstract endpoint/unicast base
      EndpointBasedClient.java   — unicast client; override readUnicastResponse()
      EndpointBasedServer.java   — unicast server; override writeUnicastResponse()
      X500Provider.java          — X500 credential/trust infrastructure; READ ONLY
      X500Client.java            — multicast client superclass; READ ONLY
      X500Server.java            — multicast server superclass; READ ONLY
      X500Constraints.java       — constraint processing; READ ONLY, no changes needed
    x500/
      sha512withecdsa/           — REFERENCE ONLY: Constants, Client, Server
                                   Structural template; do not modify or extend
```

**New packages to create** (all new files, nothing extended from x500.sha512withecdsa):

```
  spiffe/
    internal/
      SpiffeX500Provider.java    — NEW: extends X500Provider; CA-based trust
      SpiffeMulticastClient.java — NEW: extends X500Client; reads the cert reference (digest) from the packet, fetches the cert
      SpiffeMulticastServer.java — NEW: extends X500Server; writes the cert reference (digest) into the packet
    sha256withecdsa/
      Constants.java             — NEW: spiffe.SHA256withECDSA format constants
      Client.java                — NEW: MulticastClient wrapper
      Server.java                — NEW: MulticastServer wrapper
    sha512withecdsa/
      Constants.java             — NEW: spiffe.SHA512withECDSA format constants
      Client.java                — NEW: MulticastClient wrapper
      Server.java                — NEW: MulticastServer wrapper
  ssl/
    der/                         — NEW: DER unicast response (Phase 3)
      DerUnicastClient.java
      DerUnicastServer.java
```

---

## 4. Phase 1 — SPIFFE Format Constants, Client and Server Wrappers

Create the two format constant classes and their thin wrapper clients/servers.
These extend `SpiffeMulticastClient` and `SpiffeMulticastServer` (Phase 2), not
the base `X500Client`/`X500Server` directly. Phase 1 and Phase 2 are therefore
co-dependent — implement the Constants in Phase 1, but wire the Client/Server
wrappers once `SpiffeMulticastClient`/`SpiffeMulticastServer` exist in Phase 2.

### 4.1 Constants

**`spiffe/sha256withecdsa/Constants.java`** — for P-256 / embedded devices:

```java
package org.apache.river.discovery.spiffe.sha256withecdsa;

class Constants {
    static final String FORMAT_NAME         = "net.jini.discovery.spiffe.SHA256withECDSA";
    static final String SIGNATURE_ALGORITHM = "SHA256withECDSA";
    static final int    MAX_SIGNATURE_LEN   = 72;    // P-256 DER max (32+32+8 overhead)
    // "EC" is correct: DirtyChai uses SunEC, not BouncyCastle.
    static final String KEY_ALGORITHM       = "EC";
    // id-ecPublicKey (RFC 5480) — the SubjectPublicKeyInfo algorithm OID for EC keys.
    // This is what X509CertSelector.setSubjectPublicKeyAlgID() matches against.
    // NOTE: The existing x500 formats incorrectly use SIGNATURE algorithm OIDs
    // (e.g. ecdsa-with-SHA512 = 1.2.840.10045.4.3.4) here — see §8.4 for the
    // bug analysis and the fix that should be applied to those formats.
    static final String KEY_ALGORITHM_OID   = "1.2.840.10045.2.1";
    private Constants() {}
}
```

**`spiffe/sha512withecdsa/Constants.java`** — for P-384 / server nodes:

```java
package org.apache.river.discovery.spiffe.sha512withecdsa;

class Constants {
    static final String FORMAT_NAME         = "net.jini.discovery.spiffe.SHA512withECDSA";
    static final String SIGNATURE_ALGORITHM = "SHA512withECDSA";
    static final int    MAX_SIGNATURE_LEN   = 104;   // P-384 DER max; 140 for P-521
    static final String KEY_ALGORITHM       = "EC";
    // id-ecPublicKey (RFC 5480) — same rationale as SHA256 variant.
    static final String KEY_ALGORITHM_OID   = "1.2.840.10045.2.1";
    private Constants() {}
}
```

**Why `MAX_SIGNATURE_LEN = 72` for P-256:** A P-256 ECDSA DER signature encodes
two 32-byte integers (r, s). With DER INTEGER tags, lengths, and SEQUENCE overhead,
the maximum is `2 + 2 + 33 + 2 + 33 = 72` bytes (33 = 32 bytes + 1 leading zero
if high bit set). This is tighter than the 128 in the reference implementation and
matters for the MTU budget calculation (§5.1).

### 4.2 Client and Server wrappers

Each is a thin wrapper delegating to `SpiffeMulticastClient`/`SpiffeMulticastServer`
with the appropriate `Constants`. Follow the exact structure of
`x500.sha512withecdsa.Client` and `x500.sha512withecdsa.Server`:

- Same `@Requirement`/`@Capability` OSGi annotations (mandatory for service loader)
- Same `MulticastClient`/`MulticastServer` delegation pattern
- Private static inner `ClientImpl extends SpiffeMulticastClient` (not `X500Client`)
- Private static inner `ServerImpl extends SpiffeMulticastServer` (not `X500Server`)
- Javadoc referencing the correct format name (do NOT copy the SHA1withDSA typo
  from the reference `Server.java`)

Both SHA-256 and SHA-512 variants are identical in structure; only `Constants`
references differ.

---

## 5. Phase 2 — SpiffeX500Provider and SPIFFE Multicast Implementation

This is the architecturally significant phase. `SpiffeX500Provider` replaces the
static trust-store cert lookup with PKIX CA-chain validation against the SPIRE
trust bundle. `SpiffeMulticastServer` and `SpiffeMulticastClient` add a reference to
the leaf certificate (its digest) to the packet. Receivers fetch the certificate over
an authenticated connection and then validate the chain (RL-JGDMS-0255).

Both `spiffe.SHA256withECDSA` and `spiffe.SHA512withECDSA` share the same
`SpiffeX500Provider`, `SpiffeMulticastClient`, and `SpiffeMulticastServer`
infrastructure — they differ only in which `Constants` they pass to the constructor.

### 5.1 Updated multicast packet structure

The standard X500 packet is:
```
[4B: data length][plaintext data...][principal name UTF-8][signature DER]
```

For SPIFFE the verifier needs the signer's leaf certificate to validate the chain.
The announcement packet does not carry the certificate (RL-JGDMS-0255). It carries a
certificate reference, the digest of the DER-encoded leaf certificate, after the principal
name:

```
[4B: data length][plaintext data...][principal name UTF-8]
[certificate reference: digest of the leaf cert][signature DER]
```

The byte layout of the reference in this packet form is not defined here. In the DER
form it is `signerCertRef [0] IMPLICIT DigestValue` (STD-006 §7.7.7), and the digest
algorithm must be in the STD-006 §4.3 allow-list.

The multicast **request** packet still carries the certificate itself, after the principal
name (request path; pending STD-006 §10 item 23(b)):

```
[4B: data length][plaintext data...][principal name UTF-8]
[2B: cert length][cert DER bytes][signature DER]
```

This changes the `SigningBufferFactory` behaviour. The `SpiffeMulticastServer`
(announcement encoder) must write the reference. The `SpiffeMulticastClient`
(announcement decoder) must read it, fetch the certificate over an authenticated
connection, check that the certificate's digest equals the reference, and discard
the announcement if the fetch fails or the digest differs.

**Note**: This is a format-level change, not in the existing `X500Provider` base.
Create `SpiffeMulticastServer`/`SpiffeMulticastClient` as subclasses that override
the signing and decoding methods. The existing SHA256withDSA/RSA formats are
unchanged.

### 5.2 SpiffeX500Provider

```java
package org.apache.river.discovery.spiffe;

public abstract class SpiffeX500Provider extends X500Provider {
    
    // Trust material: volatile for safe publication across SvidRotationListener
    // notifications. SpiffeCredentialManager.getTrustBundle() returns X509Certificate[].
    private volatile X509Certificate[] trustBundle;
    
    // SvidRotationListener registered with SpiffeCredentialManager to refresh
    // trustBundle when SPIRE rotates the CA (rare, but must be handled).
    private final SvidRotationListener rotationListener = () -> refreshTrustBundle();
    
    protected SpiffeX500Provider(String formatName, String signatureAlgorithm,
                                  int maxSignatureLength, String keyAlgorithm,
                                  String keyAlgorithmOID) {
        super(formatName, signatureAlgorithm, maxSignatureLength,
              keyAlgorithm, keyAlgorithmOID);
        refreshTrustBundle();
        SpiffeCredentialManager.getInstance().addSvidRotationListener(rotationListener);
    }
    
    private void refreshTrustBundle() {
        SpiffeCredentialManager mgr = SpiffeCredentialManager.getInstance();
        if (mgr != null) {
            trustBundle = mgr.getTrustBundle();
        }
    }
    
    /**
     * Overrides X500Provider.getCertificate() to use PKIX chain validation
     * against the SPIRE trust bundle rather than direct trust store lookup.
     *
     * The leaf certificate does NOT arrive in the multicast packet (RL-JGDMS-0255).
     * The packet carries a reference to it (its digest, written by
     * SpiffeMulticastServer). The caller fetches the certificate over an
     * authenticated connection and checks its digest against the reference BEFORE
     * calling this method. This method validates the fetched certificate against
     * the trust bundle and returns it if valid.
     *
     * @param principal the signer's X500Principal (from the packet)
     * @param leafCert  the signer's leaf certificate (fetched over an authenticated
     *                  connection; its digest already checked against the reference
     *                  in the packet)
     * @return the validated leaf certificate, or null if validation fails
     */
    protected Certificate validateSpiffeCert(X500Principal principal,
                                              X509Certificate leafCert)
        throws CertificateException, GeneralSecurityException
    {
        // Guard: Subject DN must not be empty (deployment requirement §2.5)
        if (principal.getName().isEmpty()) {
            throw new CertificateException(
                "SPIFFE SVID has empty Subject DN. Configure SPIRE to include " +
                "a non-empty Subject DN in issued SVIDs. See deployment guide.");
        }
        
        // Verify principal name matches the cert Subject DN
        if (!principal.equals(leafCert.getSubjectX500Principal())) {
            throw new CertificateException(
                "Principal name mismatch: " + principal + " vs " +
                leafCert.getSubjectX500Principal());
        }
        
        X509Certificate[] bundle = trustBundle;
        if (bundle == null || bundle.length == 0) {
            throw new CertificateException("SPIRE trust bundle not available");
        }
        
        // PKIX validation against SPIRE CA trust bundle
        CertPathValidator validator =
            CertPathValidator.getInstance("PKIX");
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        CertPath certPath = cf.generateCertPath(
            Collections.singletonList(leafCert));
        
        Set<TrustAnchor> anchors = new HashSet<>();
        for (X509Certificate ca : bundle) {
            anchors.add(new TrustAnchor(ca, null));
        }
        PKIXParameters params = new PKIXParameters(anchors);
        params.setRevocationEnabled(false); // SVIDs are short-lived; no CRL/OCSP
        
        validator.validate(certPath, params);
        return leafCert; // throws CertPathValidatorException if invalid
    }
}
```

**[OPEN]** Confirm the exact API for `SpiffeCredentialManager.getTrustBundle()` —
the `SECURITY_MODEL.md` confirms the trust bundle is `X509Certificate[]` held by
`SpiffeCredentialManager`, but the method name needs to be verified against the
actual source.

**[OPEN]** Confirm `SpiffeCredentialManager.addSvidRotationListener(listener)` as
the registration API. `SvidRotationListener` is used by `SpiffePolicyFile`; confirm
whether it is a functional interface or has multiple methods.

### 5.3 SpiffeMulticastServer and SpiffeMulticastClient

These classes need to:
- Write/read the certificate reference (the digest of the leaf certificate) in the
  announcement packet (§5.1 packet structure). The certificate itself is never in the
  announcement packet (RL-JGDMS-0255).
- On the client: fetch the certificate over an authenticated connection, check that
  its digest equals the reference, and discard the announcement if the fetch fails
  or the digest differs. There is no fallback to an unauthenticated fetch.
- Call `validateSpiffeCert(principal, leafCert)` instead of `getCertificate(p)`

Override the `sign()` path in `SigningBufferFactory` to also write the reference.
Override the `decodeMulticastAnnouncement` to read the reference before reading the
signature. (The multicast **request** still carries the certificate itself in
STD-006 §7.7.7; whether it also moves to a reference is not ruled, STD-006 §10
item 23.)

Override the `decodeMulticastRequest` to read the certificate before reading the
signature (request path; pending STD-006 §10 item 23(b)). The request packet form is in
§5.1.

The `maxSignatureLength` in the `BufferInfo` reservation arithmetic must also
account for the length of the reference: a digest, 32 bytes for SHA-256, plus its
framing. It no longer has to hold a 400–600 byte certificate. On the request path, which
still carries the certificate, the reservation is as in §8.5 (request path; pending
STD-006 §10 item 23(b)).

**MTU: decided.** The standard Jini multicast datagram is limited, and a leaf
certificate in every announcement would have been tight for small UDP MTUs
(~1500 bytes). The operator chose a certificate reference plus a fetch
(RL-JGDMS-0255, freeze decision 20, option (b)). The other two options, the
certificate on the first announcement only and a minimum MTU, are not adopted.
The fetch itself is still open: the connection, endpoint and request are not
defined, and the bounds on fetching are not defined (STD-006 §10, item 23).

---

## 6. Phase 3 — DER Unicast Response Format

The DER unicast response replaces the Java-serialized proxy + cert-grant block.
The extension points are `protected` overrideable methods already in place.

### 6.1 DerUnicastServer

Extends `EndpointBasedServer`. Override:

```java
@Override
protected void writeUnicastResponse(OutputStream out,
                                    UnicastResponse response,
                                    Collection context)
    throws IOException
{
    // DO NOT call writeClassAnnotationCerts — deprecated and removed.
    // DO NOT call Plaintext.writeUnicastResponse — Java serialized format.
    
    // Write DER-encoded UnicastResponseRecord per STD-006 §7.7.3:
    //   host (UTF8String)
    //   port (INTEGER)
    //   groups (SEQUENCE OF UTF8String) — ORDER-SIGNIFICANT
    //   serviceId (OCTET STRING 16 bytes)
    //   proxy (ProxyDescriptor CHOICE)
    
    ServiceRegistrar reg = response.getRegistrar();
    // Extract host/port/groups from response
    // Build ProxyDescriptor from reg (JeriEndpointRecord for now)
    // Encode as DER and write to out
    
    out.flush();
}
```

**[OPEN]** The `UnicastResponse` API — confirm what fields are directly available
(host, port, groups, serviceID, registrar proxy reference). These drive the
`UnicastResponseRecord` fields.

**[OPEN]** The `ProxyDescriptor` construction — for a JVM JGDMS Registrar, the
proxy is a JERI endpoint. For an embedded device, it would be a `ServiceSpecRecord`.
The initial implementation should support `JeriEndpointRecord` only, with
`ServiceSpecRecord` deferred.

### 6.2 DerUnicastClient

Extends `EndpointBasedClient`. Override:

```java
@Override
protected UnicastResponse readUnicastResponse(InputStream in,
                                               ClassLoader defaultLoader,
                                               boolean verifyCodebaseIntegrity,
                                               ClassLoader verifierLoader,
                                               Collection context)
    throws IOException, ClassNotFoundException
{
    // DO NOT call readAnnotationCertsGrantPerm — deprecated and removed.
    // DO NOT call Plaintext.readUnicastResponse — Java serialized format.
    
    // Read DER-encoded UnicastResponseRecord per STD-006 §7.7.3.
    // Decode ProxyDescriptor CHOICE.
    // For JeriEndpointRecord: construct a JERI stub to the described endpoint.
    // Return UnicastResponse wrapping the constructed ServiceRegistrar proxy.
}
```

**[OPEN]** Constructing a `ServiceRegistrar` proxy from a `JeriEndpointRecord`
at the client side — this requires building a JERI endpoint from host/port/spiffeId
and constructing an `InvocationHandler`. Confirm the right factory path in JGDMS
for this (likely `SslEndpoint` + `AtomicILFactory`).

---

## 7. Key Files to Read Before Starting

| File | Why |
|---|---|
| `X500Provider.java` | Base class; understand `getPrivateCredentials()`, `getCertificate()`, `verify()`, and `SigningBufferFactory` fully before modifying |
| `X500Client.java` | Multicast client; study `decodeMulticastAnnouncement()` packet reading path |
| `X500Server.java` | Multicast server; study `encodeMulticastAnnouncement()` signing path |
| `EndpointBasedServer.java` | Unicast server; the `writeUnicastResponse()` and `writeClassAnnotationCerts()` methods — understand what is being replaced |
| `EndpointBasedClient.java` | Unicast client; the `readUnicastResponse()` and `readAnnotationCertsGrantPerm()` methods |
| `Constants.java` (sha256withdsa) | Template for new Constants class |
| `SECURITY_MODEL.md` §8.3 | `SpiffeCredentialManager` internals; trust bundle access; `SvidRotationListener` |
| `blog-post-3a-identity-model.md` | `WorkerSubject` ambient identity; `SpiffeCredentialManager.start()` and `LocalPrincipalProvider` registration |
| `JGDMS-STD-006-DER-WireFormat-v0.13-DRAFT.md` §7.7 | Normative ASN.1 for `MulticastAnnouncementRecord`, `MulticastRequestRecord`, `UnicastResponseRecord`, `ProxyDescriptor` |

---

## 8. Known Traps and Gotchas

### 8.1 Empty Subject DN (CRITICAL)

SPIFFE SVIDs MAY have an empty Subject DN. If `cert.getSubjectX500Principal().getName()`
returns `""`, the existing `X500Principal`-based identification and lookup will fail
silently or with a cryptic exception. Add an explicit guard with a clear error
message (§5.2 guard comment). This is a deployment configuration issue but must
be caught early.

### 8.2 `KEY_ALGORITHM = "EC"` — Settled; BouncyCastle Context

`KEY_ALGORITHM = "EC"` is confirmed correct. BouncyCastle is no longer used in
JGDMS JERI. The existing `x500.SHA512withECDSA` reference implementation uses
`"ECDSA"` because it was written for a BC JCA provider where `BCECPrivateKey.
getAlgorithm()` returned `"ECDSA"`. DirtyChai uses SunEC, which returns `"EC"`.
`SpiffeX509KeyManager.getClientAliases()` confirms `"EC"` is the expected value.

**Action**: Find and read the BC incompatibility comment in `net.jini.jeri.ssl`
(grep for "Bouncy" or "BC") to document the specific JSSE feature that was missing
or broken. This is for documentation purposes only — it does not affect implementation.

### 8.3 `WorkerIdentity` — Use `instanceof`, Not Reflection

JGDMS code that must distinguish the ambient process identity from a user/client
Subject uses `subject instanceof WorkerIdentity` — a plain Java compile-time
reference to `org.apache.river.api.security.WorkerIdentity` (§15). Do NOT use
reflective `Class.forName("javax.security.auth.WorkerSubject").isInstance(subject)`.
The split package makes reflection unnecessary and `instanceof` is the correct idiom.

The `runWithDiscoverySubject` guard:
```java
if (subject instanceof WorkerIdentity) {
    return action.run(); // ambient in ACC from bootstrap — do not use callAs
}
return Subject.callAs(subject, action::call);
```

### 8.4 `KEY_ALGORITHM_OID` — Signature OID vs Key OID Bug (pre-implementation blocker)

**This is the most important thing to verify before writing any cert-lookup code.**

An X.509 certificate contains two OID fields that are easy to confuse:

```
Certificate
  └── TBSCertificate
        ├── subjectPublicKeyInfo
        │     └── algorithm
        │           └── algorithm OID  ← KEY OID: what setSubjectPublicKeyAlgID() matches
        └── signatureAlgorithm         ← SIGNATURE OID: entirely different arc
```

`X509CertSelector.setSubjectPublicKeyAlgID(String oid)` matches against the
**SubjectPublicKeyInfo** algorithm OID — the key OID, not the signature OID.

**The existing x500 formats use the wrong OID arc:**

| Format | Current `KEY_ALGORITHM_OID` | Arc | What it actually identifies |
|---|---|---|---|
| `SHA256withDSA` | `2.16.840.1.101.3.4.3.2` | `2.16.840.1.101.3.4.3.*` | `id-dsa-with-sha256` — a **signature** OID (RFC 5758) |
| `SHA512withECDSA` | `1.2.840.10045.4.3.4` | `1.2.840.10045.4.*` | `ecdsa-with-SHA512` — a **signature** OID (RFC 5758) |

**The correct values (key OIDs, RFC 3279 / RFC 5480):**

| Key type | Correct `KEY_ALGORITHM_OID` | Standard |
|---|---|---|
| DSA | `1.2.840.10040.4.1` | `id-dsa` (RFC 3279) |
| EC  | `1.2.840.10045.2.1` | `id-ecPublicKey` (RFC 5480) |

**Impact on existing formats:** If `X500Provider.getCertificate0()` passes
`keyAlgorithmOID` directly to `setSubjectPublicKeyAlgID()`, the cert selector
never matches any certificate — no standard X.509 certificate carries a signature
algorithm OID in its SubjectPublicKeyInfo. The cert lookup silently returns null,
and multicast announcement verification fails. Whether this is a live or latent bug
depends on whether `X500Provider` falls back to subject-name-only lookup when the
selector returns nothing. **Read `X500Provider.getCertificate0()` first.**

**Impact on new SPIFFE formats:** `SpiffeX500Provider` overrides `getCertificate()`
entirely with PKIX CA-chain validation. The OID never reaches
`setSubjectPublicKeyAlgID()` at runtime. Nevertheless, using the correct OID
(`1.2.840.10045.2.1`) is mandatory:
- Documents the correct intent
- Avoids a latent trap if the base class path is ever hit
- Does not replicate the existing bug

**Action before Phase 2 implementation:**
1. Read `X500Provider.getCertificate0()` — confirm whether `keyAlgorithmOID` is
   passed to `setSubjectPublicKeyAlgID()` or used differently.
2. If it IS passed to `setSubjectPublicKeyAlgID()`:
   - Fix `x500/sha256withdsa/Constants.java`: `KEY_ALGORITHM_OID = "1.2.840.10040.4.1"`
   - Fix `x500/sha512withecdsa/Constants.java`: `KEY_ALGORITHM_OID = "1.2.840.10045.2.1"`
   - These are one-line fixes but should be in a separate commit with a clear comment
3. If it is NOT passed to `setSubjectPublicKeyAlgID()` (used differently), document
   how it IS used and confirm the new SPIFFE format value is still correct.

The new SPIFFE formats use `"1.2.840.10045.2.1"` regardless — this value is
correct by RFC 5480 and is not affected by what the existing formats do.

### 8.5 `MAX_SIGNATURE_LEN` arithmetic in SigningBufferFactory

`BufferInfo` in `X500Provider` reserves `principalName.length + maxSignatureLength`
bytes at the tail of each datagram buffer. The SPIFFE announcement carries a
certificate reference (a digest), not an inline certificate (RL-JGDMS-0255), so
the reservation grows only by the length of the reference and its framing:
`principalName.length + certRefLength + maxSignatureLength`. Verify it fits
within the datagram MTU with a header space check.

On the request path, which still carries the certificate (request path; pending STD-006
§10 item 23(b)), the reservation must grow to `principalName.length + maxCertLength + 2 +
maxSignatureLength`, that is, `2 + maxCertLength` bytes more than the plain X500 case.
P-256 certs are typically 400–600 bytes; use a configurable `MAX_CERT_LEN` constant (1024
bytes is a safe maximum), validate it at read time, and verify the datagram fits within
the MTU with a header space check.

### 8.6 Revocation must be disabled for PKIX validation

SPIFFE SVIDs are short-lived (~1 hour). They have no CRL distribution points and
no OCSP responder. `PKIXParameters.setRevocationEnabled(false)` is mandatory.
Without this the PKIX validator will attempt CRL fetching and fail or hang.

### 8.7 `writeClassAnnotationCerts` / `readAnnotationCertsGrantPerm` MUST NOT be called

These methods appear in `EndpointBasedServer` / `EndpointBasedClient`. The
`writeUnicastResponse` override in `DerUnicastServer` must NOT call either. If any
code path calls `writeClassAnnotationCerts`, the DER format will silently include
legacy cert-grant data that clients won't know how to interpret. Read the base
class implementations carefully to ensure the DER override path is clean.

### 8.8 `SvidRotationListener` is for trust bundle refresh, not SVID rotation

The SVID private key rotates hourly but the trust bundle (SPIRE CA cert) is stable
for months. Register the `SvidRotationListener` to refresh the trust bundle, but
understand that in normal operation the listener fires but the CA cert does not
change — refreshing the bundle is a no-op. Only rare SPIRE CA rotations would
cause the bundle to actually change.

### 8.9 OSGi annotations

Both `Client.java` and `Server.java` for multicast formats carry `@Requirement`
and `@Capability` annotations for OSGi service loader registration. Do not omit
these in the new classes.

### 8.10 `checkAuthenticationPermission` must be called

`X500Client.encodeMulticastRequest()` and `X500Server.encodeMulticastAnnouncement()`
both call `checkAuthenticationPermission(p, "connect"/"accept")` before accepting
a credential for use. This permission check must be preserved in any SPIFFE subclass.
The `AuthenticationPermission` for the SPIFFE workload identity must be granted in
the service's policy file. Confirm the policy grant for
`net.jini.security.AuthenticationPermission` covers `SpiffePrincipal` targets.

---

## 9. Implementation Sequence

| Phase | Work item | Complexity | Depends on |
|---|---|---|---|
| 1a | `spiffe/sha256withecdsa/Constants.java` | Trivial | Nothing |
| 1b | `spiffe/sha512withecdsa/Constants.java` | Trivial | Nothing |
| 2a | `SpiffeX500Provider.validateSpiffeCert()` + `refreshTrustBundle()` | Medium | SECURITY_MODEL.md §8.3 |
| 2b | `SpiffeX500Provider` `SvidRotationListener` registration | Low | 2a |
| 2c | `SpiffeMulticastServer` — announcement encoder that carries a certificate reference (digest), not the certificate (RL-JGDMS-0255); request encoder | Medium | 2a |
| 2d | `SpiffeMulticastClient` — announcement decoder that reads the reference, fetches the certificate over an authenticated connection, checks its digest and validates it | Medium | 2a |
| 2e | `spiffe/sha256withecdsa/Client.java`, `Server.java` wrappers | Trivial | 1a, 2c, 2d |
| 2f | `spiffe/sha512withecdsa/Client.java`, `Server.java` wrappers | Trivial | 1b, 2c, 2d |
| 2g | Integration test: both formats announce/decode round-trip with PKIX | High | 2e, 2f |
| 3a | `DerUnicastServer.writeUnicastResponse()` — DER encoder | High | STD-006 §7.7.8 |
| 3b | `DerUnicastClient.readUnicastResponse()` — DER decoder | High | 3a |
| 3c | Integration test: unicast discovery full round-trip with DER response | High | 3a, 3b |
| **4a** | **`SpireProtobuf` encode path** (`encodeX509SVIDResponse`, `encodeX509SVID`) | Low | Nothing |
| **4b** | **`MockSpireServer` — Unix socket + h2c + gRPC + SVID serving** | High | 4a |
| **4c** | **`MockSpireServer.rotateSvid()` — rotation simulation for watch stream** | Medium | 4b |
| **4d** | **QA integration tests using mock SPIRE socket** | High | 4b, 4c, 2g, 3c |
| **4e** | **Deprecate `FileSvidSource`-only test paths; migrate to mock server** | Low | 4d |

Phases 1–3 use `SpiffeCredentialManager.FileSvidSource` for credential supply.
Phase 4 replaces this with the mock SPIRE socket, enabling rotation, reconnection,
and full-stack integration tests.

Note: the `KEY_ALGORITHM` verification (2g) is low-effort but should be done early
— if "EC" doesn't match DirtyChai's SPIFFE credential key algorithm string, Constants
needs updating before any credential-dependent code can be tested.

---

## 10. Open Questions (resolve before or during implementation)

1. **`SpiffeCredentialManager.getTrustBundle()`** — confirm the exact method name
   exposing `X509Certificate[]`. Confirmed present in source (`credentialManager.
   getTrustBundle()` in `SpiffeX509TrustManager`). No action needed.

2. **`SvidRotationListener`** — confirmed as a no-default-method interface
   (bootstrap-safe); registration via `addListener(SvidRotationListener)` /
   `removeListener(SvidRotationListener)`. No action needed.

3. **BC incompatibility comment in `net.jini.jeri.ssl`** — find and read the
   comment (grep for "Bouncy" or "BC") for documentation purposes only.
   `KEY_ALGORITHM = "EC"` is settled.

4. **`KEY_ALGORITHM_OID` bug in existing formats — PRE-IMPLEMENTATION BLOCKER**
   Read `X500Provider.getCertificate0()` before writing any cert-lookup code.
   Confirm whether `keyAlgorithmOID` is passed to `setSubjectPublicKeyAlgID()`.
   If so, fix the existing format Constants (see §8.4 for correct values and
   fix procedure). This must be done before Phase 2, as `SpiffeX500Provider`
   extends `X500Provider` and must not inherit broken cert-selector behaviour.

5. **SPIFFE Subject DN in SPIRE config** — document the SPIRE registration entry
   format ensuring SVIDs include a non-empty Subject DN.

6. **Datagram MTU constraint** — DECIDED (RL-JGDMS-0255): the announcement carries a
   certificate reference (digest), not the certificate. Verify reference + principal
   name + signature fits within the configured datagram buffer. Still open: how the
   certificate is fetched (STD-006 §10, item 23).

7. **`UnicastResponse` construction from pre-built proxy stub** — confirm whether
   a subtype is needed for the `JeriEndpointRecord` client path.

8. **`JeriEndpointRecord` → JERI stub on the client** — confirm the factory path
   for constructing `SslEndpoint` + `AtomicILFactory` from `host:port:spiffeId`.

9. **`AuthenticationPermission` for `SpiffePrincipal`** — confirm the policy grant
   syntax for the SPIFFE workload principal in the service policy file.

10. **`org.apache.river.api.security` relocation** (§15) — confirm no existing
    classes in the package conflict with `SpiffePrincipal`, `WorkerIdentity`, or
    `SpiffeSubject`; confirm the DirtyChai subset module can accommodate the new
    entries before beginning relocation work.

---


## 11. Acceptance Criteria

**Phases 1–3:**
- [ ] Both `net.jini.discovery.spiffe.SHA256withECDSA` and
  `net.jini.discovery.spiffe.SHA512withECDSA` are registered via OSGi service
  loader and returned by `Discovery.getProtocol2()`.
- [ ] A Jini Registrar with a SPIFFE P-256 SVID successfully signs and sends
  multicast announcements using `spiffe.SHA256withECDSA` that a client verifies
  using only the SPIRE trust bundle (no leaf cert in trust store).
- [ ] A Jini Registrar with a SPIFFE P-384 SVID successfully signs and sends
  multicast announcements using `spiffe.SHA512withECDSA` that a client verifies
  using only the SPIRE trust bundle.
- [ ] SVID rotation during an active multicast session causes zero announcement
  verification failures for both formats.
- [ ] Unicast discovery returns a DER-encoded `UnicastResponseRecord` that a client
  decodes into a usable `ServiceRegistrar` proxy stub.
- [ ] The `writeClassAnnotationCerts`/`readAnnotationCertsGrantPerm` code paths are
  unreachable from both new format classes.
- [ ] Empty Subject DN produces a clear logged error for both formats.
- [ ] `checkAuthenticationPermission` is called on every credential used for signing.
- [ ] The existing `net.jini.discovery.x500.SHA512withECDSA` format is unmodified
  and continues to pass its existing tests.

**Phase 4 (mock SPIRE server):**
- [ ] `MockSpireServer` starts, serves test SVIDs over a Unix domain socket, and
  `SpiffeCredentialManager` connects to it and populates its `SpiffeSubject`.
- [ ] `MockSpireServer.rotateSvid()` triggers `SvidRotationListener` callbacks on
  all active `SpiffeCredentialManager` instances watching the socket.
- [ ] Full integration test: SVID rotation during active multicast → no announcement
  gaps; `SpiffeCredentialManager` atomically replaces Subject; new signing key used
  immediately by `SpiffeMulticastServer`.
- [ ] Full integration test: `SpiffeCredentialManager` reconnects after
  `MockSpireServer` restart without service interruption.
- [ ] All Phases 1–3 tests pass when using the mock SPIRE socket instead of
  `FileSvidSource`.

---


## 13. Discovery Infrastructure Integration

This section covers how the SPIFFE format providers connect to the broader discovery
infrastructure in `AbstractLookupDiscovery`, `AbstractLookupLocatorDiscovery`,
`AbstractLookupDiscoveryManager`, and `ConstrainableLookupLocator`. The format
providers themselves do not call into this infrastructure, but understanding how
they are invoked is essential for correct deployment and testing.

### 13.1 Format Loading — Bilateral Requirement

`AbstractLookupDiscovery` loads format providers once at construction:

```java
private final Discovery protocol2 = Discovery.getProtocol2(null);  // line 209
```

`Discovery.getProtocol2(null)` uses the Java service loader to find all registered
`DiscoveryFormatProvider` implementations. Format routing is by format name prefix
embedded in each packet. A packet announcing `net.jini.discovery.spiffe.SHA512withECDSA`
will be **silently discarded** on any `AbstractLookupDiscovery` instance that does
not have the `spiffe.sha512withecdsa.Client` provider registered.

**This is a bilateral deployment requirement:** both the announcing Registrar and
all receiving clients must have the relevant SPIFFE format providers registered.
The OSGi `@Capability`/`@Requirement` annotations on the `Client` and `Server`
classes (see §4.2 and the reference implementation) are what trigger service loader
registration at deployment time. Verify these are present and correct — missing
annotations are a silent failure mode that produces no error, only ignored packets.

### 13.2 DiscoveryCredentialProvider SPI — Client Credential Injection

`AbstractLookupDiscovery` has a `DiscoveryCredentialProvider` configured via
`Configuration`:

```java
discoveryCredentialProvider = (DiscoveryCredentialProvider) config.getEntry(
    ..., "discoveryCredentialProvider",
    DiscoveryCredentialProvider.class,
    NoOpDiscoveryCredentialProvider.INSTANCE);
```

When sending multicast requests, `getDiscoverySubject()` calls
`discoveryCredentialProvider.getSubject()`, and the result is passed to
`runWithDiscoverySubject(discoverySubject, action)` which runs the encoding action.

**Currently `runWithDiscoverySubject` is a no-op** — it calls `action.run()` directly
without wrapping in `Subject.callAs(subject, action)`. The SPIFFE format providers
work regardless because the WorkerSubject is already in the AccessControlContext from
the service bootstrap `doAsPrivileged`. `getPrivateCredentials()` retrieves it from
the ACC.

If a client needs to sign multicast requests with a Subject *other* than the process
WorkerSubject (e.g. in a user-driven client application), a
`SpiffeDiscoveryCredentialProvider` implementing `DiscoveryCredentialProvider` and
returning `SpiffeCredentialManager.getSubject()` would be the correct approach —
but only if `runWithDiscoverySubject` is also updated to use `Subject.callAs`.
**This is out of scope for the current implementation; document it as a future
enhancement rather than a blocking item.**

### 13.3 Constraint Enforcement — multicastAnnouncementConstraints

The `multicastAnnouncementConstraints` field in `AbstractLookupDiscovery` controls
what constraints are applied when decoding incoming multicast announcements. After
decoding, `checkAnnouncementConstraints(ann)` calls `ann.checkConstraints()` which
is implemented by the format provider's inner announcement class (see
`X500Client.X500MulticastAnnouncement.checkConstraints()` in `X500Client.java`).

The `SpiffeMulticastClient` implementation of `checkConstraints()` (§5.3) performs:
1. Principal constraint checking (`cons.checkServerPrincipal(p)`)
2. Leaf certificate chain validation against the SPIRE trust bundle
3. Signature verification

For a deployment that requires SPIFFE authentication on all multicast announcements,
the client configuration sets `multicastAnnouncementConstraints` to include
`ServerMinPrincipal` with a `SpiffePrincipal`. Announcements from non-SPIFFE
Registrars will then fail constraint checking and be discarded. This is the operator
lever for enforcing SPIFFE-only discovery zones.

### 13.4 Unicast Discovery via ConstrainableLookupLocator

For directed unicast discovery to a known embedded sidecar Registrar (rather than
waiting for multicast), a client constructs a `ConstrainableLookupLocator` with
constraints targeting the device:

```java
new ConstrainableLookupLocator(
    "device-hostname", 4160,
    new BasicMethodConstraints(
        new InvocationConstraints(
            new ServerMinPrincipal(
                new SpiffePrincipal("spiffe://jgdms.example.org/device/sensor-01")),
            null)));
```

`AbstractLookupLocatorDiscovery` extracts these constraints (lines 236–240) and
passes them to `getRegistrar(ic, context)` which calls the unicast discovery path.
The `DerUnicastClient` (Phase 3) would then connect to the device, send the
handshake, and decode the DER `UnicastResponseRecord`.

The `ConstrainableLookupLocator` is the correct way to target a specific embedded
device by SPIFFE ID. Ensure the `DerUnicastClient` correctly handles the
`ServerMinPrincipal(SpiffePrincipal)` constraint in its `getEndpoint()` method —
the SPIFFE ID in the constraint must be matched against the SVID presented during
TLS. This is handled by the existing `SslEndpoint` SPIFFE-aware TLS layer, not by
the unicast response DER decoder.

### 13.5 Announcement Timer and Format Continuity

`AbstractLookupDiscovery` tracks the last announcement time per Registrar
(`AnnouncementTimerThread`). After 3× the announcement interval without a packet,
the Registrar is considered unreachable and discarded. For an embedded sidecar
Registrar, ensure the announcement interval is configured appropriately for the
network and that the device reliably sends on schedule. SVID rotation (§2.2) does
not interrupt announcements since signing always uses the current credential.

### 13.6 Key Files Added to §7 (Read Before Starting)

| File | Why |
|---|---|
| `AbstractLookupDiscovery.java` | Format loading (line 209), credential provider (lines 282/1419), `Requestor` thread (line 710), `decodeMulticastAnnouncement` (line 2758), `checkAnnouncementConstraints` (line 2797), `getDiscovery()` routing (line 2957) |
| `AbstractLookupLocatorDiscovery.java` | Unicast constraint extraction (lines 236–240), `getRegistrar` invocation path |
| `ConstrainableLookupLocator.java` | How clients target specific Registrars by address + SPIFFE principal constraint; `@AtomicSerial` implementation shows correct pattern |

---

## 12. Relationship to Standards Documents

| Standard | Relevance |
|---|---|
| JGDMS-STD-006 v0.5-DRAFT §7.7.7 | Normative wire types: `MulticastAnnouncementRecord`, `MulticastRequestRecord`; format variants table; SPIFFE Subject DN requirement |
| JGDMS-STD-006 v0.5-DRAFT §7.7.8 | `UnicastResponseRecord`; deprecation of `writeClassAnnotationCerts`; extension points |
| JGDMS-STD-006 §8 | Codebase annotations deprecated; the `writeClassAnnotationCerts` path does not appear in DER format |
| JGDMS-STD-003 | WorkerSubject is the ambient process identity; `getPrivateCredentials()` retrieves it via ACC |
| SECURITY_MODEL.md §8.3 | `SpiffeCredentialManager`, trust bundle, `SvidRotationListener` |
| blog-post-3a-identity-model.md | `WorkerSubject` baking into ACC via `doAsPrivileged`; `LocalPrincipalProvider` |

## 15. org.apache.river.api.security Relocation Plan

This section covers the changes needed in both JGDMS and DirtyChai to enable
type-safe SPIFFE identity handling without a compile-time dependency on DirtyChai.

### 15.1 The Split Package Mechanism

`org.apache.river.api.security` is a split package:
- **JGDMS** holds the complete class set — used for compilation on standard JDK and
  at runtime on standard OpenJDK
- **DirtyChai** holds a subset — at runtime on DirtyChai these shadow the JGDMS
  versions because DirtyChai loads them from `java.base` before the application
  classpath

Three additions are needed:

| Class | Action | JGDMS version | DirtyChai version |
|---|---|---|---|
| `SpiffePrincipal` | Move from `net.jini.jeri.ssl` | Full implementation (unchanged) | Same API |
| `WorkerIdentity` | Create new marker interface | Marker interface | Same interface; `WorkerSubject implements WorkerIdentity` in DirtyChai JDK |
| `SpiffeSubject` | Extract from `SpiffeCredentialManager` inner class | `extends Subject implements WorkerIdentity` | `extends WorkerSubject` (inherits `WorkerIdentity`) |

### 15.2 WorkerIdentity Marker Interface

```java
// org.apache.river.api.security.WorkerIdentity (both JGDMS and DirtyChai)
/**
 * Marker interface for the ambient process workload identity Subject.
 * Implemented by WorkerSubject in DirtyChai; directly by SpiffeSubject
 * in the JGDMS compile-time stub.
 *
 * JGDMS code uses: subject instanceof WorkerIdentity
 * Do NOT use reflection (Class.forName / isInstance) — the split package
 * makes that unnecessary.
 */
public interface WorkerIdentity {}
```

In DirtyChai, `javax.security.auth.WorkerSubject` gains:
```java
public sealed class WorkerSubject extends Subject
    implements org.apache.river.api.security.WorkerIdentity
    permits org.apache.river.api.security.SpiffeSubject { ... }
```

### 15.3 SpiffeSubject Extraction

**JGDMS version** (compile-time; standard OpenJDK runtime):
```java
// org.apache.river.api.security.SpiffeSubject  (JGDMS)
public final class SpiffeSubject extends Subject implements WorkerIdentity {
    public SpiffeSubject(boolean readOnly,
                         Set<? extends Principal> principals,
                         Set<?> pubCredentials,
                         Set<?> privCredentials) {
        super(readOnly, principals, pubCredentials, privCredentials);
        SecurityManager sm = System.getSecurityManager();
        if (sm != null) {
            sm.checkPermission(new java.security.Permission(
                "javax.security.auth.AuthPermission") {
                @Override public boolean implies(java.security.Permission p) {
                    return false;
                }
            });
            // Use: new javax.security.auth.AuthPermission("createSpiffeSubject")
        }
    }
}
```

**DirtyChai version** (production runtime — shadows JGDMS version):
```java
// org.apache.river.api.security.SpiffeSubject  (DirtyChai subset)
public final class SpiffeSubject extends javax.security.auth.WorkerSubject {
    // inherits WorkerIdentity transitively via WorkerSubject
    SpiffeSubject(boolean readOnly,
                  Set<? extends Principal> principals,
                  Set<?> pubCredentials,
                  Set<?> privCredentials) {
        super(readOnly, principals, pubCredentials, privCredentials);
        SecurityManager sm = System.getSecurityManager();
        if (sm != null) {
            sm.checkPermission(
                new javax.security.auth.AuthPermission("createSpiffeSubject"));
        }
    }
}
```

The `private` constructor in the current `SpiffeCredentialManager.SpiffeSubject`
becomes package-private (within `org.apache.river.api.security`). Construction
is still gated by `AuthPermission("createSpiffeSubject")` when a SecurityManager
is present. In developer TCP testing (no SecurityManager) the check is a no-op.

### 15.4 SpiffeCredentialManager Update

`SpiffeCredentialManager.updateSubjectInternal()` gains `SpiffePrincipal` in the
principals set (fixing the missing-principal bug), and constructs the relocated
`SpiffeSubject`:

```java
// import org.apache.river.api.security.SpiffePrincipal;
// import org.apache.river.api.security.SpiffeSubject;

Set<Principal> principals = new LinkedHashSet<>();
principals.add(leafCert.getSubjectX500Principal());
for (SpiffePrincipal sp : SpiffePrincipal.fromCertificate(leafCert)) {
    principals.add(sp);  // NOW ADDED — was missing, breaking ServerMinPrincipal
}
Subject subject = new SpiffeSubject(
    true,
    Collections.unmodifiableSet(principals),
    Collections.unmodifiableSet(pubCreds),
    Collections.unmodifiableSet(privCreds));
```

### 15.5 Cascade Changes

| File | Change |
|---|---|
| `SpiffeLoginModule` | Update import: `net.jini.jeri.ssl.SpiffePrincipal` → `org.apache.river.api.security.SpiffePrincipal` |
| `SpiffeX509TrustManager` | Replace inline URI-SAN extraction with `SpiffePrincipal.fromCertificate()` |
| `SpiffeX509KeyManager` | No change needed |
| Policy files | Update `grant principal` clauses: `net.jini.jeri.ssl.SpiffePrincipal` → `org.apache.river.api.security.SpiffePrincipal` |
| `ServerMinPrincipal` usages | Update import in constraint construction |
| JGDMS `runWithDiscoverySubject` | Replace reflective `isInstance` with `subject instanceof WorkerIdentity` |
| `SslEndpointImpl.getCallContext()` | Replace `instanceof WorkerSubject` checks with `instanceof WorkerIdentity` |
| `x500/sha256withdsa/Constants.java` | Fix OID: `KEY_ALGORITHM_OID = "1.2.840.10040.4.1"` (`id-dsa`) — **if** `getCertificate0()` passes it to `setSubjectPublicKeyAlgID()` (see §8.4) |
| `x500/sha512withecdsa/Constants.java` | Fix OID: `KEY_ALGORITHM_OID = "1.2.840.10045.2.1"` (`id-ecPublicKey`) — same condition |

### 15.6 What NOT to Change

- `SpiffeSubjectHolder` — still holds `Subject` (return type unchanged); at runtime
  on DirtyChai it will hold a `SpiffeSubject` which IS a `WorkerIdentity`
- `SpiffeDiscoveryCredentialProvider` — unchanged; returns `SpiffeSubjectHolder.get()`
- `SpiffeLoginModule.commit()` — still populates the JAAS-provided `Subject`
  (cannot change its type); vanilla `Subject` is correct for QA client authentication

### 15.7 Sequence

Do the relocation BEFORE implementing the discovery format providers, since
`SpiffeX500Provider.validateSpiffeCert()` uses `SpiffePrincipal.fromCertificate()`
and the `WorkerIdentity` guard. If relocation is deferred, use the
`net.jini.jeri.ssl.SpiffePrincipal` reference as a temporary compile-time
workaround and update imports when the relocation lands.
