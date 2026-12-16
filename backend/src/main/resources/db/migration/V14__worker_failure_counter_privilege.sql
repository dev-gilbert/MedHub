-- Phase 1.8: permit the isolated worker to increment its own delivery failure counter.
GRANT UPDATE (failure_count)
    ON invitation_delivery_outbox TO medhub_worker;
