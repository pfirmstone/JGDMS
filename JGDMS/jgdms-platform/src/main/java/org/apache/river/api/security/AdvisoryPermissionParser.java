/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.apache.river.api.security;

import java.security.Permission;
import java.security.UnresolvedPermission;



/**
 * Utility class to make working with PERMISSIONS.LIST files easier.
 *
 */
public final class AdvisoryPermissionParser {

    /**
     * Parses the encoded permission and instantiates it using the provided
     * ClassLoader.
     * 
     * @param encodedPermission
     * @param loader
     * @return 
     */
    public static Permission parse(String encodedPermission, ClassLoader loader) {
	Entry entry = parseEntry(encodedPermission);
	try {
	    // Can't call LoadClass.forName from ext loader,
	    // ext loader used to enable package access to PolicyUtils
	    //
	    // The type is chosen by whoever wrote the line, which for a
	    // codebase's PERMISSIONS.LIST is the codebase.  It is loaded without
	    // being initialised, and nothing of it runs unless it is a
	    // Permission.  Until 2026-12-23 any class the loader has was
	    // initialised and its public (String, String), (String) or ()
	    // constructor was run with the line's arguments, in the privileged
	    // scope of the class loader that read the list; the cast to
	    // Permission failed only afterwards (Fable review round 5; measured,
	    // AdvisoryPermissionParserTest and CodebaseVerificationResolveTest).
	    // A jar whose list names such a class is COMPLIANT to the bytecode
	    // analysis, which reads the type only as a name.
	    Class<?> klass = Class.forName(entry.getType(), false, loader);
	    if (Permission.class.isAssignableFrom(klass)) {
		return PolicyUtils.instantiatePermission(klass, entry.getName(), entry.getActions());
	    }
	} catch (Exception e) {
	    // not there, or it cannot be constructed: unresolved, as below
	}
	return new UnresolvedPermission(entry.getType(), entry.getName(), entry.getActions(), null);
    }

    /**
     * Whether a line of a {@code PERMISSIONS.LIST} is one to be parsed: not
     * blank, and not a comment ({@code #} or {@code //}).  The class loader and
     * the bytecode analysis both ask here, so that neither takes for a comment a
     * line the other acts on.
     *
     * @param line one line of the list
     * @return {@code true} if the line should be parsed
     */
    public static boolean isPermissionLine(String line) {
	String trim = line.trim();
	return !(trim.isEmpty() || trim.startsWith("#") || trim.startsWith("//"));
    }

    /**
     * The type, name and actions an encoded permission declares.  No class is
     * loaded, so this can be asked of a list from a jar that is not trusted.
     * {@link #parse} reads the line through this method: what it cannot read,
     * {@code parse} cannot read either.
     *
     * @param encodedPermission one line in the form {@code (type "name" "actions")}
     * @return the parts of the line
     * @throws IllegalArgumentException if the line is not in that form
     */
    public static Entry parseEntry(String encodedPermission) {
	if (encodedPermission == null) {
	    throw new NullPointerException("missing encoded permission");
	}
	if (encodedPermission.length() == 0) {
	    throw new IllegalArgumentException("empty encoded permission");
	}
	String parsedType = null;
	String parsedName = null;
	String parsedActions = null;
	try {
	    char[] encoded = encodedPermission.toCharArray();
	    int length = encoded.length;
	    int pos = 0;

	    /* skip whitespace */
	    while (Character.isWhitespace(encoded[pos])) {
		pos++;
	    }

	    /* the first character must be '(' */
	    if (encoded[pos] != '(') {
		throw new IllegalArgumentException("expecting open parenthesis");
	    }
	    pos++;

	    /* skip whitespace */
	    while (Character.isWhitespace(encoded[pos])) {
		pos++;
	    }

	    /* type is not quoted or encoded */
	    int begin = pos;
	    while (!Character.isWhitespace(encoded[pos])
		    && (encoded[pos] != ')')) {
		pos++;
	    }
	    if (pos == begin || encoded[begin] == '"') {
		throw new IllegalArgumentException("expecting type");
	    }
	    parsedType = new String(encoded, begin, pos - begin);

	    /* skip whitespace */
	    while (Character.isWhitespace(encoded[pos])) {
		pos++;
	    }

	    /* type may be followed by name which is quoted and encoded */
	    if (encoded[pos] == '"') {
		pos++;
		begin = pos;
		while (encoded[pos] != '"') {
		    if (encoded[pos] == '\\') {
			pos++;
		    }
		    pos++;
		}
		parsedName = unescapeString(encoded, begin, pos);
		pos++;
		
		if (Character.isWhitespace(encoded[pos])) {
		    /* skip whitespace */
		    while (Character.isWhitespace(encoded[pos])) {
			pos++;
		    }

		    /*
		     * name may be followed by actions which is quoted and
		     * encoded
		     */
		    if (encoded[pos] == '"') {
			pos++;
			begin = pos;
			while (encoded[pos] != '"') {
			    if (encoded[pos] == '\\') {
				pos++;
			    }
			    pos++;
			}
			parsedActions = unescapeString(encoded, begin, pos);
			pos++;

			/* skip whitespace */
			while (Character.isWhitespace(encoded[pos])) {
			    pos++;
			}
		    }
		}
	    }

	    /* the final character must be ')' */
	    char c = encoded[pos];
	    pos++;
	    while ((pos < length) && Character.isWhitespace(encoded[pos])) {
		pos++;
	    }
	    if ((c != ')') || (pos != length)) {
		throw new IllegalArgumentException(
			"expecting close parenthesis");
	    }
	} catch (ArrayIndexOutOfBoundsException e) {
	    throw new IllegalArgumentException("parsing terminated abruptly");
	}
	return new Entry(parsedType, parsedName, parsedActions);
    }

    /** The parts of one encoded permission, as {@link #parseEntry} reads them. */
    public static final class Entry {

	private final String type;
	private final String name;
	private final String actions;

	Entry(String type, String name, String actions) {
	    this.type = type;
	    this.name = name;
	    this.actions = actions;
	}

	/** @return the class name of the permission, never {@code null} */
	public String getType() {
	    return type;
	}

	/** @return the target name, or {@code null} if the line has none */
	public String getName() {
	    return name;
	}

	/** @return the actions, or {@code null} if the line has none */
	public String getActions() {
	    return actions;
	}
    }
    
    public static String getEncoded(Permission perm){
	return getEncoded(perm.getClass().getCanonicalName(), perm.getName(), perm.getActions());
    }

    /**
     * Returns the string encoding of this <code>Permission</code> in a form
     * suitable for restoring this <code>Permission</code>.
     *
     * <p>
     * The encoded format is:
     *
     * <pre>
     * (type)
     * </pre>
     *
     * or
     *
     * <pre>
     * (type &quot;name&quot;)
     * </pre>
     *
     * or
     *
     * <pre>
     * (type &quot;name&quot; &quot;actions&quot;)
     * </pre>
     *
     * where <i>name</i> and <i>actions</i> are strings that must be encoded for
     * proper parsing. Specifically, the <code>&quot;</code>,<code>\</code>,
     * carriage return, and line feed characters must be escaped using
     * <code>\&quot;</code>, <code>\\</code>,<code>\r</code>, and
     * <code>\n</code>, respectively.
     *
     * <p>
     * The encoded string contains no leading or trailing whitespace characters.
     * A single space character is used between <i>type</i> and
     * &quot;<i>name</i>&quot; and between &quot;<i>name</i>&quot; and
     * &quot;<i>actions</i>&quot;.
     *
     * @return The string encoding of this <code>PermissionInfo</code>.
     */
    public static String getEncoded(String type, String name, String actions) {
	StringBuilder output = new StringBuilder(
		8
		+ type.length()
		+ ((((name == null) ? 0 : name.length()) + ((actions == null) ? 0
		: actions.length())) << 1));
	output.append('(');
	output.append(type);
	if (name != null) {
	    output.append(" \"");
	    escapeString(name, output);
	    if (actions != null) {
		output.append("\" \"");
		escapeString(actions, output);
	    }
	    output.append('\"');
	}
	output.append(')');
	return output.toString();
    }

    /**
     * This escapes the quotes, backslashes, \n, and \r in the string using a
     * backslash and appends the newly escaped string to a StringBuilder.
     */
    private static void escapeString(String str, StringBuilder output) {
	int len = str.length();
	for (int i = 0; i < len; i++) {
	    char c = str.charAt(i);
	    switch (c) {
		case '"':
		case '\\':
		    output.append('\\');
		    output.append(c);
		    break;
		case '\r':
		    output.append("\\r");
		    break;
		case '\n':
		    output.append("\\n");
		    break;
		default:
		    output.append(c);
		    break;
	    }
	}
    }

    /**
     * Takes an encoded character array and decodes it into a new String.
     */
    private static String unescapeString(char[] str, int begin, int end) {
	StringBuilder output = new StringBuilder(end - begin);
	for (int i = begin; i < end; i++) {
	    char c = str[i];
	    if (c == '\\') {
		i++;
		if (i < end) {
		    c = str[i];
		    switch (c) {
			case '"':
			case '\\':
			    break;
			case 'r':
			    c = '\r';
			    break;
			case 'n':
			    c = '\n';
			    break;
			default:
			    c = '\\';
			    i--;
			    break;
		    }
		}
	    }
	    output.append(c);
	}
	
	return output.toString();
    }
    
}
