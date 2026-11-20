<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        // One inexpensive admission lock serializes duplicate/rate/queue checks.
        Schema::create('email_admission', function (Blueprint $table) {
            $table->unsignedInteger('id')->primary();
        });
        DB::table('email_admission')->insert(['id' => 1]);
        Schema::create('email_messages', function (Blueprint $table) {
            $table->uuid('id')->primary();
            $table->string('envelope_key', 64)->unique();
            $table->string('fingerprint', 64);
            $table->string('sender_hash', 64)->index();
            $table->string('auth_nonce_hash', 64)->nullable()->unique();
            $table->foreignId('actor_id')->nullable()->constrained('users')->nullOnDelete();
            $table->string('command', 32)->nullable();
            $table->string('status', 20);
            $table->string('result_code', 32);
            $table->timestamp('created_at')->index();
        });
        Schema::create('email_outbox', function (Blueprint $table) {
            $table->uuid('id')->primary();
            $table->foreignUuid('message_id')->unique()->constrained('email_messages');
            $table->string('recipient', 254);
            $table->text('body');
            $table->string('status', 20)->default('pending')->index();
            $table->unsignedSmallInteger('attempts')->default(0);
            $table->timestamp('available_at')->index();
            $table->timestamp('created_at');
        });
        Schema::create('email_local_deliveries', function (Blueprint $table) {
            $table->uuid('outbox_id')->primary();
            $table->foreign('outbox_id')->references('id')->on('email_outbox');
            $table->timestamp('delivered_at');
        });
        Schema::create('email_audit_events', function (Blueprint $table) {
            $table->id();
            $table->uuid('correlation_id')->index();
            $table->string('event', 32);
            $table->string('diagnostic', 255)->nullable();
            $table->timestamp('created_at')->index();
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('email_audit_events');
        Schema::dropIfExists('email_local_deliveries');
        Schema::dropIfExists('email_outbox');
        Schema::dropIfExists('email_messages');
        Schema::dropIfExists('email_admission');
    }
};
