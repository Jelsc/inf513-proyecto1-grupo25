<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::create('email_outbox_attachments', function (Blueprint $table) {
            $table->foreignUuid('outbox_id')->primary()->constrained('email_outbox')->cascadeOnDelete();
            $table->foreignId('academic_product_file_id')->constrained('academic_product_files')->restrictOnDelete();
            $table->string('filename', 255);
            $table->string('mime_type', 127);
            $table->unsignedBigInteger('size_bytes');
            $table->char('sha256', 64);
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('email_outbox_attachments');
    }
};
