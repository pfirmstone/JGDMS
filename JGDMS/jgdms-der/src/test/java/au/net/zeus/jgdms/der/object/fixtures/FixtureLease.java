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

package au.net.zeus.jgdms.der.object.fixtures;

import java.io.IOException;
import net.jini.core.lease.Lease;
import net.jini.core.lease.LeaseMap;
import org.apache.river.api.io.AtomicSerial;

/**
 * A minimal {@code @AtomicSerial} {@link Lease}, for round-tripping
 * {@code net.jini.core.event.EventRegistration}. Only {@link #getExpiration()} is meaningful;
 * the operations that would talk to a grantor are refused.
 */
@AtomicSerial
public class FixtureLease implements Lease {

    public static AtomicSerial.SerialForm[] serialForm() {
        return new AtomicSerial.SerialForm[] {
            new AtomicSerial.SerialForm("expiration", long.class),
        };
    }

    public static void serialize(AtomicSerial.PutArg arg, FixtureLease o) throws IOException {
        arg.put("expiration", o.expiration);
        arg.writeArgs();
    }

    private final long expiration;

    public FixtureLease(long expiration) {
        this.expiration = expiration;
    }

    public FixtureLease(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
        expiration = arg.get("expiration", 0L);
    }

    @Override
    public long getExpiration() {
        return expiration;
    }

    @Override
    public void cancel() {
        throw new UnsupportedOperationException();
    }

    @Override
    public void renew(long duration) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void setSerialFormat(int format) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int getSerialFormat() {
        return Lease.ABSOLUTE;
    }

    @Override
    public LeaseMap<? extends Lease, Long> createLeaseMap(long duration) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean canBatch(Lease lease) {
        return false;
    }
}
