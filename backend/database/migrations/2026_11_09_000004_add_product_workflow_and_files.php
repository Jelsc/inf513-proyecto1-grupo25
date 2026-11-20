<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::table('academic_products', function (Blueprint $table) {
            $table->timestamp('submitted_at')->nullable();
            $table->timestamp('approved_at')->nullable();
            $table->timestamp('published_at')->nullable()->index();
        });

        Schema::create('academic_product_files', function (Blueprint $table) {
            $table->id();
            $table->foreignId('academic_product_id')->constrained('academic_products')->cascadeOnDelete();
            $table->foreignId('uploaded_by_id')->constrained('users')->restrictOnDelete();
            $table->foreignId('archived_by_id')->nullable()->constrained('users')->nullOnDelete();
            $table->string('disk', 80);
            $table->string('path', 500)->unique();
            $table->string('original_name', 255);
            $table->string('mime_type', 120);
            $table->string('extension', 10);
            $table->unsignedBigInteger('size_bytes');
            $table->char('sha256', 64);
            $table->unsignedInteger('version');
            $table->boolean('is_primary')->default(false);
            $table->boolean('is_active')->default(true)->index();
            $table->timestamp('archived_at')->nullable();
            $table->timestamps();
            $table->unique(['academic_product_id', 'version']);
            $table->index(['academic_product_id', 'is_active', 'is_primary']);
        });

        Schema::create('academic_product_review_events', function (Blueprint $table) {
            $table->id();
            $table->foreignId('academic_product_id')->constrained('academic_products')->cascadeOnDelete();
            $table->foreignId('actor_id')->constrained('users')->restrictOnDelete();
            $table->string('from_status', 20)->nullable();
            $table->string('to_status', 20);
            $table->text('note')->nullable();
            $table->timestamps();
            $table->index(['academic_product_id', 'created_at']);
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('academic_product_review_events');
        Schema::dropIfExists('academic_product_files');

        Schema::table('academic_products', function (Blueprint $table) {
            $table->dropColumn(['submitted_at', 'approved_at', 'published_at']);
        });
    }
};
