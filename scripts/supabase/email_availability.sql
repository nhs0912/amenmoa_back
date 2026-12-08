BEGIN;

CREATE OR REPLACE FUNCTION public.amenmoa_email_exists(p_email text)
RETURNS boolean
LANGUAGE sql
STABLE
STRICT
SECURITY DEFINER
SET search_path = ''
AS $$
    SELECT EXISTS (
        SELECT 1
        FROM auth.users
        WHERE email = pg_catalog.lower(pg_catalog.btrim(p_email))
    );
$$;

REVOKE ALL ON FUNCTION public.amenmoa_email_exists(text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.amenmoa_email_exists(text) TO service_role;

COMMIT;
