<?php

namespace App\Email;

use Illuminate\Support\Facades\DB;

class LocalReplyTransport
{
    public function deliver(object $reply): void
    {
        // Durable local sink only: never invoke Mail, SMTP, HTTP or a shell.
        DB::table('email_local_deliveries')->insertOrIgnore(['outbox_id' => $reply->id, 'delivered_at' => now()]);
    }
}
