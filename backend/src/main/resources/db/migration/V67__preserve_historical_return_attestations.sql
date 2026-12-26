-- Preserve pre-attestation historical returns as unknown; never fabricate an attestation retroactively.
ALTER TABLE public.pharmacy_dispense_returns
  DROP CONSTRAINT IF EXISTS pharmacy_dispense_return_unadministered_check;

-- V66's default false was only a migration placeholder for pre-existing rows.
UPDATE public.pharmacy_dispense_returns
SET unadministered_confirmed=NULL
WHERE unadministered_confirmed=false;

ALTER TABLE public.pharmacy_dispense_returns
  ALTER COLUMN unadministered_confirmed DROP NOT NULL,
  ALTER COLUMN unadministered_confirmed DROP DEFAULT,
  ADD CONSTRAINT pharmacy_dispense_return_unadministered_check
    CHECK(unadministered_confirmed IS NULL OR unadministered_confirmed=true);

-- The insert trigger continues to require TRUE for every new return record.
