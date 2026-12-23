/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

/**
 * Client-side code for services reached through dynamic proxies. It is
 * installed with the client, never downloaded.
 *
 * <p>Contract for every class in this module:
 * <ul>
 * <li>No mutable static state. One copy is shared by every service proxy in a
 *     class loader, so anything static and mutable lets one service or caller
 *     affect another. State belongs to instances; configuration and class
 *     loaders are passed in.</li>
 * <li>No check made here is an authority boundary. A caller can use the
 *     proxy without this code, so a service enforces its own permissions and
 *     limits.</li>
 * </ul>
 */
package au.net.zeus.jgdms.client;
