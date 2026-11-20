<?php

namespace App\Email;

use Illuminate\Support\Facades\DB;
use Throwable;

class OutboxDrainer
{
    public function __construct(private LocalReplyTransport $transport, private EmailAudit $audit) {}

    public function drain(int $limit = 20): int
    {
        $count = 0;
        for ($index = 0; $index < min(max($limit, 1), 100); $index++) {
            $handled = DB::transaction(function (): bool {
                $reply = DB::table('email_outbox')->where('status', 'pending')->where('available_at', '<=', now())
                    ->orderBy('created_at')->orderBy('id')->lockForUpdate()->first();
                if (! $reply) {
                    return false;
                }
                $attempts = $reply->attempts + 1;
                try {
                    DB::transaction(fn () => $this->transport->deliver($reply));
                    $status = 'delivered';
                } catch (Throwable $exception) {
                    $status = $attempts >= 5 ? 'dead' : 'pending';
                    $this->audit->record($reply->message_id, 'delivery_failed', $exception);
                }
                DB::table('email_outbox')->where('id', $reply->id)->update([
                    'attempts' => $attempts, 'status' => $status,
                    'available_at' => now()->addSeconds(min(3600, 30 * (2 ** $attempts))),
                ]);
                $this->audit->record($reply->message_id, 'outbox_'.$status);

                return true;
            }, 3);
            if (! $handled) {
                break;
            }
            $count++;
        }

        return $count;
    }
}
