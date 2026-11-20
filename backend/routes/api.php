<?php

use App\Http\Controllers\Api\AcademicProductController;
use App\Http\Controllers\Api\AcademicProductFileController;
use App\Http\Controllers\Api\AcademicProductWorkflowController;
use App\Http\Controllers\Api\AuthController;
use App\Http\Controllers\Api\CatalogTaxonomyController;
use App\Http\Controllers\Api\ExtensionRecordController;
use App\Http\Controllers\Api\ExtensionTypeController;
use App\Http\Controllers\Api\NavigationMenuController;
use App\Http\Controllers\Api\NewsManagementController;
use App\Http\Controllers\Api\PortalController;
use App\Http\Controllers\Api\RepositoryMetricsController;
use App\Http\Controllers\Api\ResearchProjectController;
use App\Http\Controllers\Api\UserManagementController;
use App\Http\Middleware\EnsureActiveAccount;
use Illuminate\Support\Facades\Route;

Route::get('/health', function () {
    return response()->json([
        'status' => 'ok',
        'service' => 'academic-repository-api',
    ]);
});

Route::get('/navigation-menu', [NavigationMenuController::class, 'index']);

Route::middleware('throttle:5,1')->post('/login', [AuthController::class, 'login']);
Route::get('/portal/home', [PortalController::class, 'home']);
Route::get('/portal/products', [PortalController::class, 'searchProducts']);
Route::get('/portal/product-filters', [PortalController::class, 'productFilterOptions']);
Route::get('/portal/news/{slug}', [PortalController::class, 'showNews']);
Route::get('/portal/products/{code}', [PortalController::class, 'showProduct']);
Route::get('/portal/products/{code}/file', [PortalController::class, 'downloadProductFile']);
Route::middleware('throttle:60,1')->get('/metrics/page-visits', [RepositoryMetricsController::class, 'pageVisitCount']);
Route::middleware('throttle:30,1')->post('/metrics/page-visits', [RepositoryMetricsController::class, 'pageVisit']);

Route::middleware(['auth:sanctum', EnsureActiveAccount::class])->group(function () {
    Route::post('/logout', [AuthController::class, 'logout']);
    Route::get('/user', [AuthController::class, 'current']);

    Route::middleware('can:manage-users')->get('/admin/reports', [RepositoryMetricsController::class, 'reports']);
    Route::middleware('can:manage-users')->get('/admin/login-events', [RepositoryMetricsController::class, 'loginEvents']);

    Route::get('/catalog/products', [AcademicProductController::class, 'index']);
    Route::post('/catalog/products', [AcademicProductController::class, 'store']);
    Route::put('/catalog/products/{product}', [AcademicProductController::class, 'update']);
    Route::patch('/catalog/products/{product}', [AcademicProductController::class, 'update']);
    Route::get('/catalog/products/{product}/files', [AcademicProductFileController::class, 'index']);
    Route::post('/catalog/products/{product}/files', [AcademicProductFileController::class, 'store']);
    Route::patch('/catalog/products/{product}/files/{fileId}/primary', [AcademicProductFileController::class, 'makePrimary']);
    Route::post('/catalog/products/{product}/files/{fileId}/archive', [AcademicProductFileController::class, 'archive']);
    Route::get('/catalog/products/{product}/files/{fileId}/download', [AcademicProductFileController::class, 'download']);
    Route::get('/catalog/products/{product}/history', [AcademicProductWorkflowController::class, 'history']);
    Route::post('/catalog/products/{product}/submit', [AcademicProductWorkflowController::class, 'submit']);
    Route::post('/catalog/products/{product}/revise', [AcademicProductWorkflowController::class, 'revise']);
    Route::get('/catalog/taxonomies', [CatalogTaxonomyController::class, 'index']);

    Route::get('/research/projects', [ResearchProjectController::class, 'index']);
    Route::post('/research/projects', [ResearchProjectController::class, 'store']);
    Route::put('/research/projects/{project}', [ResearchProjectController::class, 'update']);
    Route::patch('/research/projects/{project}', [ResearchProjectController::class, 'update']);

    Route::get('/extension/types', [ExtensionTypeController::class, 'index']);
    Route::get('/extension/records', [ExtensionRecordController::class, 'index']);
    Route::post('/extension/records', [ExtensionRecordController::class, 'store']);
    Route::put('/extension/records/{record}', [ExtensionRecordController::class, 'update']);
    Route::patch('/extension/records/{record}', [ExtensionRecordController::class, 'update']);

    Route::middleware('can:manage-catalog')->prefix('admin/catalog')->group(function () {
        Route::get('/review-queue', [AcademicProductWorkflowController::class, 'reviewQueue']);
        Route::post('/products/{product}/observe', [AcademicProductWorkflowController::class, 'observe']);
        Route::post('/products/{product}/reject', [AcademicProductWorkflowController::class, 'reject']);
        Route::post('/products/{product}/approve', [AcademicProductWorkflowController::class, 'approve']);
        Route::post('/products/{product}/publish', [AcademicProductWorkflowController::class, 'publish']);
    });

    Route::middleware('can:manage-catalog')->prefix('admin/catalog/taxonomies')->group(function () {
        Route::get('/{taxonomy}', [CatalogTaxonomyController::class, 'administrationIndex'])
            ->whereIn('taxonomy', ['product-types', 'research-lines', 'subject-areas']);
        Route::post('/{taxonomy}', [CatalogTaxonomyController::class, 'store'])
            ->whereIn('taxonomy', ['product-types', 'research-lines', 'subject-areas']);
        Route::put('/{taxonomy}/{taxonomyId}', [CatalogTaxonomyController::class, 'update'])
            ->whereIn('taxonomy', ['product-types', 'research-lines', 'subject-areas']);
        Route::patch('/{taxonomy}/{taxonomyId}', [CatalogTaxonomyController::class, 'update'])
            ->whereIn('taxonomy', ['product-types', 'research-lines', 'subject-areas']);
    });

    Route::middleware('can:manage-catalog')->prefix('admin/extension/types')->group(function () {
        Route::get('/', [ExtensionTypeController::class, 'administrationIndex']);
        Route::post('/', [ExtensionTypeController::class, 'store']);
        Route::put('/{extensionType}', [ExtensionTypeController::class, 'update']);
        Route::patch('/{extensionType}', [ExtensionTypeController::class, 'update']);
    });

    Route::middleware('can:manage-users')->prefix('admin/users')->group(function () {
        Route::get('/', [UserManagementController::class, 'index']);
        Route::post('/', [UserManagementController::class, 'store']);
        Route::put('/{user}', [UserManagementController::class, 'update']);
        Route::patch('/{user}', [UserManagementController::class, 'update']);
    });

    Route::middleware('can:manage-news')->prefix('admin/news')->group(function () {
        Route::get('/', [NewsManagementController::class, 'index']);
        Route::post('/', [NewsManagementController::class, 'store']);
        Route::put('/{newsItem}', [NewsManagementController::class, 'update']);
        Route::patch('/{newsItem}', [NewsManagementController::class, 'update']);
        Route::post('/{newsItem}/publish', [NewsManagementController::class, 'publish']);
    });
});
