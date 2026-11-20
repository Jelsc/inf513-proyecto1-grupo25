<?php

return [
    // Reserved .invalid addresses are local fixture identities, not real mailboxes.
    'recipient' => env('P1_EMAIL_RECIPIENT', 'repository@p1.invalid'),
    'origin_domains' => explode(',', env('P1_EMAIL_ORIGIN_DOMAINS', 'example.invalid')),
    // JSON object: normalized sender => independent random secret (at least 32 bytes).
    'trust_keys' => json_decode(env('P1_EMAIL_TRUST_KEYS', '{}'), true) ?: [],
    'max_message_bytes' => 7100000,
    'max_regular_message_bytes' => 32768,
    'max_attachment_bytes' => 5242880,
    'max_subject_bytes' => 8192,
    'max_parameter_bytes' => 6000,
    'max_parameters' => 6,
    'max_pending' => 1000,
    'sender_hour_limit' => 30,
    'signature_ttl' => 300,
];
