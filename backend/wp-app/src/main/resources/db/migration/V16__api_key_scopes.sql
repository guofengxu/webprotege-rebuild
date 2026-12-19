-- API key scopes (ADR-015 / P8-02). Existing keys become FULL via the default.

alter table api_keys
    add column scope text not null default 'FULL'
        check (scope in ('READ', 'PROPOSE', 'FULL'));
