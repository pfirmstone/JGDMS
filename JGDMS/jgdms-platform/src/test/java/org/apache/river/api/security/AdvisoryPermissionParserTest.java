

package org.apache.river.api.security;

import java.security.Permission;
import java.util.PropertyPermission;
import static org.junit.Assert.*;
import org.junit.Test;
import org.apache.river.api.security.AdvisoryPermissionParser;

/**
 *
 * @author peter
 */
public class AdvisoryPermissionParserTest {
    
    public AdvisoryPermissionParserTest() {
    }

    /**
     * Test of parse method, of class AdvisoryPermissionParser.
     */
    @Test
    public void testParse() {
	System.out.println("parse");
	String encodedPermission ="(java.util.PropertyPermission \"org.apache.river.outrigger.maxServerQueryTimeout\" \"read\")";
	ClassLoader loader = null;
	Permission expResult = new PropertyPermission("org.apache.river.outrigger.maxServerQueryTimeout", "read");
	Permission result = AdvisoryPermissionParser.parse(encodedPermission, loader);
	assertEquals(expResult, result);
	// TODO review the generated test code and remove the default call to fail.
//	fail("The test case is a prototype.");
    }

    /**
     * Test of getEncoded method, of class AdvisoryPermissionParser.
     */
    @Test
    public void testGetEncoded_Permission() {
	System.out.println("getEncoded");
	Permission perm = new PropertyPermission("org.apache.river.outrigger.maxServerQueryTimeout", "read");
	String expResult = "(java.util.PropertyPermission \"org.apache.river.outrigger.maxServerQueryTimeout\" \"read\")";
	String result = AdvisoryPermissionParser.getEncoded(perm);
	assertEquals(expResult, result);
	// TODO review the generated test code and remove the default call to fail.
//	fail("The test case is a prototype.");
    }

    /** What ran of {@link NotAPermission}: 100 for its static initialiser, 1 for each constructor call. */
    static final java.util.concurrent.atomic.AtomicInteger RAN =
	    new java.util.concurrent.atomic.AtomicInteger();

    /** Not a Permission, with every constructor a line of a list can ask for. */
    public static final class NotAPermission {
	static {
	    RAN.addAndGet(100);
	}

	public NotAPermission() {
	    RAN.incrementAndGet();
	}

	public NotAPermission(String name) {
	    RAN.incrementAndGet();
	}

	public NotAPermission(String name, String actions) {
	    RAN.incrementAndGet();
	}
    }

    /**
     * A line of a PERMISSIONS.LIST is written by the codebase, and its type is
     * any class name.  The class was initialised and its constructor run with
     * the line's name and actions before the result was cast to Permission
     * (Fable review round 5, 2026-12-23).  Runtime tier: fast.
     */
    @Test
    public void testParse_aTypeThatIsNotAPermission_runsNoneOfItsCode() {
	String type = "org.apache.river.api.security.AdvisoryPermissionParserTest$NotAPermission";
	ClassLoader loader = AdvisoryPermissionParserTest.class.getClassLoader();
	String[] lines = {
	    new StringBuilder("(").append(type).append(" \"name\" \"actions\")").toString(),
	    new StringBuilder("(").append(type).append(" \"name\")").toString(),
	    new StringBuilder("(").append(type).append(")").toString()
	};
	for (String line : lines) {
	    Permission result = AdvisoryPermissionParser.parse(line, loader);
	    assertEquals(new StringBuilder("code of a class that is not a Permission ran for ").append(line).toString(),
		    0, RAN.get());
	    assertTrue(result instanceof java.security.UnresolvedPermission);
	    assertEquals(type, ((java.security.UnresolvedPermission) result).getUnresolvedType());
	}
    }

    /** The same door where a policy file is read: no constructor of a class that is not a Permission. */
    @Test
    public void testInstantiatePermission_refusesAClassThatIsNotAPermission() throws Exception {
	final java.util.concurrent.atomic.AtomicInteger made = MADE;
	try {
	    PolicyUtils.instantiatePermission(Built.class, "name", "actions");
	    fail("a class that is not a Permission was instantiated");
	} catch (IllegalArgumentException expected) {
	    assertEquals("its constructor ran first", 0, made.get());
	}
    }

    static final java.util.concurrent.atomic.AtomicInteger MADE =
	    new java.util.concurrent.atomic.AtomicInteger();

    /** Not a Permission; counts its constructions. */
    public static final class Built {
	public Built(String name, String actions) {
	    MADE.incrementAndGet();
	}
    }

}
