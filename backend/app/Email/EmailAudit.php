<?php

namespace App\Email;

use Illuminate\Support\Facades\DB;
use Throwable;

class EmailAudit
{
    public function record(string $id, string $event, ?Throwable $exception = null): void
    {
        // Never serialize an exception: messages/trace arguments can contain SQL, bodies or secrets.
        $diagnostic = $exception ? $exception::class.':'.$exception->getCode() : null;
        DB::table('email_audit_events')->insert([
            'correlation_id' => $id, 'event' => $event,
            'diagnostic' => $diagnostic, 'created_at' => now(),
        ]);
    }
}
