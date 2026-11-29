INSERT INTO matches (match_id, primary_provider)
VALUES ('match-1001', 'provider-a');

INSERT INTO provider_match (provider, provider_match_id, match_id)
VALUES
    ('provider-a', 'a-match-1001', 'match-1001'),
    ('provider-b', 'b-match-1001', 'match-1001');
