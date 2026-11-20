<?php

namespace Tests\Feature;

use App\Models\AcademicProduct;
use App\Models\User;
use App\Services\AcademicProductService;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Schema;
use Tests\TestCase;

class ReusedBackendTest extends TestCase
{
    use RefreshDatabase;

    public function test_reused_schema_and_service_boot_without_seeded_accounts(): void
    {
        $this->assertSame('sqlite', DB::getDriverName());
        $this->assertSame(':memory:', DB::connection()->getDatabaseName());
        $this->assertTrue(Schema::hasTable('academic_products'));
        $this->assertTrue(Schema::hasTable('research_projects'));
        $this->assertTrue(Schema::hasTable('extension_records'));
        $this->assertSame(0, User::count());
        $this->assertSame(0, AcademicProduct::count());
        $this->assertSame(0, app(AcademicProductService::class)->searchPublished([])->total());
    }
}
