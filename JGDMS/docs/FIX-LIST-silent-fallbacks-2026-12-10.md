# Fix list: three places in JGDMS that carry on after a failure

Written 2026-12-10 by Claude (claude-sonnet-5-5), session 94aeb4c7-5d51-45df-883a-5e7960ab69c6.
Source read: JGDMS `trunk` at `97495dd37`.

None of the three is fixed. All three come from reading the source; none has been executed or has a test.
The suggested fixes are proposals, not operator decisions.

| # | Where | What goes wrong | Register |
|---|---|---|---|
| 1 | `net.jini.loader.ClassLoading` | Falls back to the JDK's class loader when its own provider fails to load | CL-UPMERGE-0001 |
| 2 | Reggie `Item` | Keeps a proxy's old constraints when applying new ones fails | CL-UPMERGE-0002 |
| 3 | Outrigger `EntryRep` | Turns a field that fails to decode into `null` | CL-UPMERGE-0003 |

Read each entry with `python -I E:\Claude\claim_register\claim_register.py show <ID>`.

Suggested order: 1, 3, 2.

## 1. `ClassLoading` falls back to the JDK's class loader

File: `JGDMS/jgdms-platform/src/main/java/net/jini/loader/ClassLoading.java`

### What happens

- The static initialiser calls `provider(null, ...)`, which loops over the `RMIClassLoaderSpi` providers.
- The loop catches `Throwable` (anchor: `"error loading RMIClassLoaderSpi: {0}"`), logs at `CONFIG` and carries on.
- If the wanted provider is not found, `provider` is set to `null`. The only trace is a `CONFIG` message, `loaded: java.rmi.server.RMIClassLoader`.
- A `SecurityException` (including one wrapped in `ExceptionInInitializerError`) is saved in the static field `exception`.
- `exception` is read in one place only, `getClassLoader` (anchor: `if (exception != null) throw exception;`).
- `loadClass`, `loadProxyClass` and `getClassAnnotation` test only `provider != null`, then call `RMIClassLoader`.

So the saved `SecurityException` does not stop classes being loaded through the JDK loader.

### How it could be triggered

- A grant missing from a deployed policy, so that loading the provider throws `SecurityException`.
- The provider's jar missing or broken, or `net.jini.loader.ClassLoading.provider` misspelt.
- Any other `Throwable` while the provider loads, including `StackOverflowError`.
  A deliberate overflow is unlikely to work: the class initialises before downloaded code can run (reasoned, not tested).

### What must keep working

Setting `net.jini.loader.ClassLoading.provider` to `java.rmi.server.RMIClassLoader` selects the JDK loader on purpose
(anchor: `"java.rmi.server.RMIClassLoader".equals(name)`).

### Suggested fix

- Keep "the JDK loader was asked for" apart from "the provider failed to load".
- On failure, remember the cause and make `getClassLoader`, `loadClass` and `loadProxyClass` throw. Decide separately what `getClassAnnotation` should do.
- Log the failure at `WARNING` or higher.
- Do not throw from the static initialiser: that leaves `ClassLoading` unusable for the whole JVM, with only `NoClassDefFoundError` to diagnose it.
- Let a later successful `installNewProvider` clear the remembered failure. No caller of `installNewProvider` was found in JGDMS Java sources (`git grep`).

### Test to write

Each case needs its own JVM, because the state is static.

- Provider constructor throws a `RuntimeException`: `loadClass` and `loadProxyClass` fail.
- Provider constructor throws a `SecurityException`: the same.
- Property set to `java.rmi.server.RMIClassLoader`: loading still works.

Existing test nearby: `qa/jtreg/net/jini/loader/ClassLoading/verifyBeforeLoading/`.

## 2. Reggie keeps a proxy's old constraints

File: `JGDMS/services/reggie/reggie-dl/src/main/java/org/apache/river/reggie/proxy/Item.java`, method `reconstrainBootstrapProxy`

### What happens

- The method applies new constraints to a registrar event's bootstrap proxy.
- It catches `Throwable`, calls `RegistrarProxy.handleException(e)` and returns the original wrapper.
- `handleException` rethrows an `Error` only if it is not a `LinkageError`, `OutOfMemoryError` or `StackOverflowError`. Everything else, `SecurityException` included, is logged at `INFO`.
- This is deliberate: the javadoc says "On any failure, falls back to relaying the original wrapper unchanged".
- The javadoc also says the only user is `ConstrainableRegistrarEvent#setConstraints`, on the client side.

So a caller of `setConstraints` can be handed a proxy that does not have the constraints it asked for, with no exception.

### What limits it

`LookupCacheImpl` (in `jgdms-lib`) runs `cache.sdm.bootstrapProxyPreparer.prepareProxy(proxy)` on the bootstrap proxy before using it.
Whether the configured preparer imposes the needed constraints was not checked.
Code that relies on `setConstraints` alone has no such second step.

### Suggested fix

Return `null` instead of the original wrapper when applying the constraints fails.
The method already returns `null` when there is no wrapper, and `LookupCacheImpl` already checks for a `null` bootstrap proxy.
The other choice is to let `setConstraints` throw, which is stricter and changes behaviour more.

A proxy that does not implement `RemoteMethodControl` is also returned unchanged. Decide whether that is intended before changing it.

### Test to write

A bootstrap proxy whose `setConstraints` throws: the reconstrained event must not hand out the unconstrained proxy.

## 3. Outrigger turns an undecodable field into `null`

File: `JGDMS/services/outrigger/outrigger-dl/src/main/java/org/apache/river/outrigger/proxy/EntryRep.java`, method `entryViaSerialEntry`

### What happens

- For a `@SerialEntry` class, each field is decoded inside `try { ... } catch (Throwable e) { rawValues[i] = null; }`.
- The entry's constructor then receives `null` for that field. Nothing is logged.
- The other path in the same class, `entry()` for classes without `@SerialEntry`, collects the bad fields and throws `UnusableEntryException`.
- The javadoc of `entry()` promises that exception when a field cannot be deserialised.

### Why it matters

- The application gets an entry with a field missing and no sign that anything failed.
- In a template, `null` matches anything. Reusing such an entry as a template could match, or take, entries it should not (reasoned from JavaSpaces matching rules, not tested).
- `OutOfMemoryError` and `StackOverflowError` are swallowed too.

### Suggested fix

Collect the failed fields and throw `UnusableEntryException`, as the other path does.
There is no partly built entry object at that point in this path, so the exception has to be built without one.

### Test to write

A `@SerialEntry` entry with one field that cannot be decoded: `entry()` must throw `UnusableEntryException` naming the field.

### Related, check before editing

CL-LATTICE-0034 and CL-LATTICE-0039 are another session's open entries about the same method and the field decoder it calls. They are different defects. They were not checked here.

Reggie's `EntryRep` also substitutes `null` for a value it cannot unmarshal, but it logs the failure. It is not counted as a defect here.

## Security review

All three are in code that handles untrusted input or applies security constraints.
The machine-wide rule applies: the change gets its usual review and a blind Fable review as well, and the Fable reviewer must be told it may fix what it finds.

## How these were found, and what was not looked at

Search: `catch` clauses naming `Throwable`, `Error`, `StackOverflowError`, `VirtualMachineError`, `LinkageError`, `NoClassDefFoundError` or `ExceptionInInitializerError`.
It matched 413 clauses in 158 `.java` files under `JGDMS/`, tests included (2026-12-10).
Each one read was judged on one question: after the failure, does the code carry on with something weaker?

Read: `jgdms-platform`, `jgdms-jeri` (`net/jini/jeri` only), `jgdms-security-jwt`, `jgdms-der`, `jgdms-pref-class-loader`, the bytecode-analysis visitors, `policy-condenser`, the Reggie proxy classes and `RegistrarImpl`, Outrigger's filter, projection and entry classes, Phoenix, and the policy-service, verdict-registry and JFR telemetry handlers.

Not read: `jgdms-jeri` internals (`org/apache/river/jeri/internal`: mux, HTTP, selection), Mercury, Mahalo, Norm, Fiddler, the rest of Outrigger including its persistence store, `jgdms-collections`, `jgdms-lib`, `jgdms-activation`, the other tools, the browser.

Not covered by the search at all: `catch (Exception ...)` around a reflective or executor call, where an `Error` arrives wrapped.

Elsewhere the handlers read either rethrew or failed closed: DER decoding, filter evaluation, bytecode analysis, JWT login and the isolated-process handoff.
