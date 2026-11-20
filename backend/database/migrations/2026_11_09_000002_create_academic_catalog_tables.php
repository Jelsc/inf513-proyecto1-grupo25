<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::create('product_types', function (Blueprint $table) {
            $table->id();
            $table->string('name', 160)->unique();
            $table->string('group', 20)->index();
            $table->boolean('is_active')->default(true)->index();
            $table->timestamps();
        });

        Schema::create('research_lines', function (Blueprint $table) {
            $table->id();
            $table->string('name', 160)->unique();
            $table->boolean('is_active')->default(true)->index();
            $table->timestamps();
        });

        Schema::create('subject_areas', function (Blueprint $table) {
            $table->id();
            $table->string('name', 160)->unique();
            $table->boolean('is_active')->default(true)->index();
            $table->timestamps();
        });

        Schema::create('academic_authors', function (Blueprint $table) {
            $table->id();
            $table->string('name', 200);
            $table->timestamps();
        });

        Schema::create('academic_products', function (Blueprint $table) {
            $table->id();
            $table->string('code', 30)->unique();
            $table->foreignId('owner_id')->constrained('users')->restrictOnDelete();
            $table->foreignId('product_type_id')->constrained('product_types')->restrictOnDelete();
            $table->foreignId('research_line_id')->constrained('research_lines')->restrictOnDelete();
            $table->foreignId('subject_area_id')->constrained('subject_areas')->restrictOnDelete();
            $table->string('title', 255);
            $table->string('career_unit', 200);
            $table->unsignedSmallInteger('production_year');
            $table->text('summary');
            $table->json('keywords');
            $table->string('status', 20)->default('draft')->index();
            $table->timestamps();
            $table->index(['owner_id', 'updated_at']);
        });

        Schema::create('academic_product_authors', function (Blueprint $table) {
            $table->foreignId('academic_product_id')->constrained('academic_products')->cascadeOnDelete();
            $table->foreignId('academic_author_id')->constrained('academic_authors')->cascadeOnDelete();
            $table->unsignedSmallInteger('position');
            $table->primary(['academic_product_id', 'academic_author_id']);
            $table->unique(['academic_product_id', 'position']);
        });

        $now = now();
        DB::table('product_types')->insert([
            ['name' => 'Proyecto de investigación', 'group' => 'research', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'PIA', 'group' => 'research', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Proyecto de semillero', 'group' => 'research', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Artículo', 'group' => 'research', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Presentación', 'group' => 'research', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Informe técnico', 'group' => 'research', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Trabajo de investigación', 'group' => 'research', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Proyecto de extensión', 'group' => 'extension', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Pasantía', 'group' => 'extension', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Consultoría académica', 'group' => 'extension', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Proyecto con empresa u organización', 'group' => 'extension', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Actividad social', 'group' => 'extension', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Libro', 'group' => 'academic', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Manual', 'group' => 'academic', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Guía académica', 'group' => 'academic', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Material didáctico', 'group' => 'academic', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Informe institucional', 'group' => 'academic', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
        ]);
    }

    public function down(): void
    {
        Schema::dropIfExists('academic_product_authors');
        Schema::dropIfExists('academic_products');
        Schema::dropIfExists('academic_authors');
        Schema::dropIfExists('subject_areas');
        Schema::dropIfExists('research_lines');
        Schema::dropIfExists('product_types');
    }
};
