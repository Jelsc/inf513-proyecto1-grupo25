<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::create('research_projects', function (Blueprint $table) {
            $table->id();
            $table->foreignId('owner_id')->constrained('users')->restrictOnDelete();
            $table->foreignId('research_line_id')->constrained('research_lines')->restrictOnDelete();
            $table->string('title', 255);
            $table->date('start_date')->nullable();
            $table->date('end_date')->nullable();
            $table->text('summary');
            $table->string('status', 20)->default('draft')->index();
            $table->timestamps();
            $table->index(['owner_id', 'updated_at']);
        });

        Schema::create('researchers', function (Blueprint $table) {
            $table->id();
            $table->string('name', 200);
            $table->string('career_unit', 200)->nullable();
            $table->timestamps();
        });

        Schema::create('research_project_researchers', function (Blueprint $table) {
            $table->foreignId('research_project_id')->constrained('research_projects')->cascadeOnDelete();
            $table->foreignId('researcher_id')->constrained('researchers')->cascadeOnDelete();
            $table->unsignedSmallInteger('position');
            $table->primary(['research_project_id', 'researcher_id']);
            $table->unique(['research_project_id', 'position']);
        });

        Schema::create('research_project_products', function (Blueprint $table) {
            $table->foreignId('research_project_id')->constrained('research_projects')->cascadeOnDelete();
            $table->foreignId('academic_product_id')->constrained('academic_products')->restrictOnDelete();
            $table->primary(['research_project_id', 'academic_product_id']);
        });

        Schema::create('extension_types', function (Blueprint $table) {
            $table->id();
            $table->string('name', 160)->unique();
            $table->boolean('is_active')->default(true)->index();
            $table->timestamps();
        });

        Schema::create('extension_records', function (Blueprint $table) {
            $table->id();
            $table->foreignId('owner_id')->constrained('users')->restrictOnDelete();
            $table->foreignId('extension_type_id')->constrained('extension_types')->restrictOnDelete();
            $table->string('title', 255);
            $table->string('organization_name', 255)->nullable();
            $table->date('start_date')->nullable();
            $table->date('end_date')->nullable();
            $table->text('summary');
            $table->string('status', 20)->default('draft')->index();
            $table->timestamps();
            $table->index(['owner_id', 'updated_at']);
        });

        Schema::create('extension_participants', function (Blueprint $table) {
            $table->id();
            $table->string('name', 200);
            $table->timestamps();
        });

        Schema::create('extension_record_participants', function (Blueprint $table) {
            $table->foreignId('extension_record_id')->constrained('extension_records')->cascadeOnDelete();
            $table->foreignId('extension_participant_id')->constrained('extension_participants')->cascadeOnDelete();
            $table->unsignedSmallInteger('position');
            $table->primary(['extension_record_id', 'extension_participant_id']);
            $table->unique(['extension_record_id', 'position']);
        });

        $now = now();
        DB::table('extension_types')->insert([
            ['name' => 'Convenio', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Pasantía', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Consultoría académica', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Proyecto con empresa u organización', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Actividad social', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
            ['name' => 'Programa', 'is_active' => true, 'created_at' => $now, 'updated_at' => $now],
        ]);
    }

    public function down(): void
    {
        Schema::dropIfExists('extension_record_participants');
        Schema::dropIfExists('extension_participants');
        Schema::dropIfExists('extension_records');
        Schema::dropIfExists('extension_types');
        Schema::dropIfExists('research_project_products');
        Schema::dropIfExists('research_project_researchers');
        Schema::dropIfExists('researchers');
        Schema::dropIfExists('research_projects');
    }
};
