<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::create('navigation_items', function (Blueprint $table) {
            $table->id();
            $table->string('route_key', 40)->unique();
            $table->string('label', 80);
            $table->json('roles');
            $table->unsignedSmallInteger('sort_order')->default(0);
            $table->boolean('is_visible')->default(true);
            $table->timestamps();
        });

        $now = now();
        DB::table('navigation_items')->insert([
            ['route_key' => 'portal', 'label' => 'Portal', 'roles' => json_encode(['visitor', 'teacher', 'student', 'administrator']), 'sort_order' => 10, 'is_visible' => true, 'created_at' => $now, 'updated_at' => $now],
            ['route_key' => 'news-admin', 'label' => 'Noticias', 'roles' => json_encode(['administrator']), 'sort_order' => 20, 'is_visible' => true, 'created_at' => $now, 'updated_at' => $now],
            ['route_key' => 'catalog', 'label' => 'Catálogo académico', 'roles' => json_encode(['teacher', 'student', 'administrator']), 'sort_order' => 30, 'is_visible' => true, 'created_at' => $now, 'updated_at' => $now],
            ['route_key' => 'research-extension', 'label' => 'Investigación y extensión', 'roles' => json_encode(['teacher', 'student', 'administrator']), 'sort_order' => 40, 'is_visible' => true, 'created_at' => $now, 'updated_at' => $now],
            ['route_key' => 'users', 'label' => 'Cuentas de usuario', 'roles' => json_encode(['administrator']), 'sort_order' => 50, 'is_visible' => true, 'created_at' => $now, 'updated_at' => $now],
            ['route_key' => 'reports', 'label' => 'Informes y estadísticas', 'roles' => json_encode(['administrator']), 'sort_order' => 60, 'is_visible' => true, 'created_at' => $now, 'updated_at' => $now],
        ]);
    }

    public function down(): void
    {
        Schema::dropIfExists('navigation_items');
    }
};
