package com.teamai.orchestrator.infrastructure.security;

import org.springframework.security.crypto.password.PasswordEncoder;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/** Bound simultaneous Argon2 allocations across registration and login, including unknown accounts. */
final class BoundedPasswordEncoder implements PasswordEncoder {
    private final PasswordEncoder delegate;
    private final Semaphore slots = new Semaphore(4);

    BoundedPasswordEncoder(PasswordEncoder delegate) { this.delegate = delegate; }

    public String encode(CharSequence raw) { return bounded(() -> delegate.encode(raw)); }
    public boolean matches(CharSequence raw, String encoded) { return bounded(() -> delegate.matches(raw, encoded)); }
    public boolean upgradeEncoding(String encoded) { return delegate.upgradeEncoding(encoded); }

    private <T> T bounded(Supplier<T> operation) {
        if (!slots.tryAcquire()) throw new AuthRateLimiter.Limited(1);
        try { return operation.get(); }
        finally { slots.release(); }
    }
}
