# JGDMS - Java/Jini Global Distributed Micro Services.

## Getting Started

New to JGDMS? See **[GETTING_STARTED.md](GETTING_STARTED.md)** for a step-by-step guide covering prerequisites, building from source, running the Hello World example, and creating your first service.

## Build instructions
From command or shell prompt:

$ mvn -f JGDMS/pom.xml package

For unit tests:

$mvn -f JGDMS/pom.xml test

After successfully testing the above, integration and regression tests can be run by:

$export JSK_HOME=  /* path to current directory or set this property in build.properties*/

$ cd qa

$ ant build

$ ant run-all

$ ant jtreg

The regression tests ($ ant run-all) take approximately 24 hours to complete.

The jtreg tests take about half an hour to complete, you'll need to manually install jtreg, refer to http://openjdk.java.net/jtreg/

## This software is forked from Apache River trunk, it is designed with internet security in mind and provides:
* ObjectInput and ObjectOutput implementations for hardening deserialization in the presence of untrusted input.
* TLSv1.3 Stateless Encrypted endpoints for RPC communication over untrusted networks.
* IPv6 Multicast Discovery using X500 distinguished names with various integrity checking hash functions provided.
* Unicast Discovery over a TLSv1.3 connection with an SHA-224, SHA-256, SHA-384 or SHA-512 hash function to validate data sent and received at both ends prior to sending a response.
* Dynamically granting DownloadPermission and DeSerialization permission to trusted authenticated lookup services during unicast discovery.
* Lookup Service registrar to search services available from various arbitrary third parties.
* Lookup method that allows authentication of third parties, using a bootstrap proxy, prior granting DownloadPermission and DeSerialization permission for service utilisation.
* Invocation and Method constraints.

## Planned:
* JGDMS is intended to work with services written in Rust and Haskell as well as Java: peer implementations of JERI, Atomic DER and CEL are planned, but so far only design documents exist and no Rust or Haskell code has been written (see JGDMS/docs/SOW-Rust-Haskell-JERI-AtomicDER-CEL-Implementation-Plan.md).

## Old Discussion forum (please use github Discussions):
https://groups.google.com/forum/#!forum/river-secure-ipv6-discovery

## Notables:
* Worlds fastest, highly scalable, Java security policy provider.
* RFC3986URLClassLoader is much faster than Java's built in URLClassLoader.
* RFC3986 compliant Uri.
* Atomic DER Serialization outperforms standard Java Serialization.
* Unnecessary DNS calls have been eliminated.
* Hi performance lookup service method delays or avoids unnecessary codebase downloads.

## For secuity reasons, Java 24 and later versions are not supported.
* Authorization is a foundational component of JGDMS, required to limit privileges between cooperating, trusted but independant parties.  Just because you trust to do business with someone, doesn't mean you would allow them to access all your personal information.
* DirtyChai limits what untrusted code can do, and with JGDMS you can ensure that users are only granted privileges using the code you intended them to use.  Process isolation is not sufficient for untrusted code, because of timing attacks, so the system isolation design runs untrusted code on separate hardware: see the [design](https://github.com/pfirmstone/JGDMS/blob/trunk/JGDMS/docs/relay-isolation/DESIGN-security.md) and the [Proxy host board layouts](https://github.com/pfirmstone/JGDMS/blob/trunk/JGDMS/docs/LAYOUT-proxy-host-board-2026-11-25.html).  It is at design stage.
* If you would like to assist maintaining a fork of Java that includes Authorization, please get in touch. https://github.com/pfirmstone/DirtyChai

* https://youtu.be/uVob-4aXbxY
* OpenJDK now has a trusted code model that is incompatible with JGDMS, even earlier versions of OpenJDK with SecurityManager have issues with Ambient authority, DirtyChai provides an untrusted code model that addresses ambient authority. 
