<?php

namespace App\Repositories;

use App\Models\AcademicAuthor;
use App\Models\AcademicProduct;
use App\Models\AcademicProductFile;
use App\Models\ProductType;
use App\Models\ResearchLine;
use App\Models\SubjectArea;
use App\Models\User;
use Illuminate\Contracts\Pagination\LengthAwarePaginator;
use Illuminate\Database\Eloquent\Builder;
use Illuminate\Support\Facades\DB;

class AcademicProductRepository
{
    public function paginate(User $user, bool $administrator, array $filters, int $perPage): LengthAwarePaginator
    {
        return $this->queryWithRelations()
            ->when(! $administrator, fn (Builder $query) => $query->where('owner_id', $user->id))
            ->when($filters['search'] ?? null, function (Builder $query, string $search): void {
                $term = '%'.mb_strtolower(trim($search)).'%';
                $query->where(function (Builder $matches) use ($term): void {
                    $matches->whereRaw('LOWER(title) LIKE ?', [$term])
                        ->orWhereRaw('LOWER(code) LIKE ?', [$term])
                        ->orWhereRaw('LOWER(summary) LIKE ?', [$term])
                        ->orWhereHas('authors', fn (Builder $authors) => $authors->whereRaw('LOWER(name) LIKE ?', [$term]));
                });
            })
            ->when($filters['product_type_id'] ?? null, fn (Builder $query, int $id) => $query->where('product_type_id', $id))
            ->orderByDesc('updated_at')
            ->orderByDesc('id')
            ->paginate($perPage);
    }

    public function create(array $attributes, User $owner, array $authorNames): AcademicProduct
    {
        return DB::transaction(function () use ($attributes, $owner, $authorNames): AcademicProduct {
            $product = AcademicProduct::query()->create([
                ...$attributes,
                'owner_id' => $owner->id,
                'status' => 'draft',
            ]);
            $this->replaceAuthors($product, $authorNames);

            return $this->findWithRelations($product->id);
        });
    }

    public function update(AcademicProduct $product, array $attributes, ?array $authorNames): AcademicProduct
    {
        return DB::transaction(function () use ($product, $attributes, $authorNames): AcademicProduct {
            $locked = AcademicProduct::query()->whereKey($product->id)->lockForUpdate()->firstOrFail();
            abort_unless(in_array($locked->status, ['draft', 'observed'], true), 409, 'El producto no se puede editar en su estado actual.');
            $locked->update($attributes);
            if ($authorNames !== null) {
                $this->replaceAuthors($locked, $authorNames);
            }

            return $this->findWithRelations($locked->id);
        });
    }

    public function find(AcademicProduct $product): AcademicProduct
    {
        return $this->findWithRelations($product->id);
    }

    public function featured(): array
    {
        return $this->featuredQuery()
            ->where('status', 'published')
            ->orderByDesc('updated_at')
            ->limit(6)
            ->get()
            ->map(fn (AcademicProduct $product) => $this->presentPublic($product))
            ->all();
    }

    public function findPublishedByCode(string $code): ?AcademicProduct
    {
        return $this->featuredQuery()->where('status', 'published')->where('code', $code)->first();
    }

    public function paginatePublished(array $filters, int $perPage, int $page): LengthAwarePaginator
    {
        return $this->publicQuery()
            ->where('status', 'published')
            ->when($filters['search'] ?? null, function (Builder $query, string $search): void {
                $term = '%'.mb_strtolower(trim($search)).'%';
                $query->where(function (Builder $matches) use ($term): void {
                    $matches->whereRaw('LOWER(title) LIKE ?', [$term])
                        ->orWhereRaw('LOWER(code) LIKE ?', [$term])
                        ->orWhereRaw('LOWER(summary) LIKE ?', [$term])
                        ->orWhereRaw('LOWER(CAST(keywords AS TEXT)) LIKE ?', [$term])
                        ->orWhereHas('authors', fn (Builder $authors) => $authors->whereRaw('LOWER(name) LIKE ?', [$term]));
                });
            })
            ->when($filters['year'] ?? null, fn (Builder $query, int $year) => $query->where('production_year', $year))
            ->when($filters['product_type_id'] ?? null, fn (Builder $query, int $id) => $query->where('product_type_id', $id))
            ->when($filters['research_line_id'] ?? null, fn (Builder $query, int $id) => $query->where('research_line_id', $id))
            ->when($filters['subject_area_id'] ?? null, fn (Builder $query, int $id) => $query->where('subject_area_id', $id))
            ->orderByDesc('published_at')->orderBy('code')
            ->paginate($perPage, ['*'], 'page', $page)
            ->through(fn (AcademicProduct $product) => $this->presentPublic($product));
    }

    public function publicFilterOptions(): array
    {
        return [
            'years' => AcademicProduct::query()->where('status', 'published')->distinct()->orderByDesc('production_year')->pluck('production_year'),
            'product_types' => ProductType::query()->where('is_active', true)->orderBy('name')->get(['id', 'name', 'group']),
            'research_lines' => ResearchLine::query()->where('is_active', true)->orderBy('name')->get(['id', 'name']),
            'subject_areas' => SubjectArea::query()->where('is_active', true)->orderBy('name')->get(['id', 'name']),
        ];
    }

    public function findFile(AcademicProduct $product, int $fileId): ?AcademicProductFile
    {
        return $product->files()->whereKey($fileId)->first();
    }

    public function activePrimaryFile(AcademicProduct $product): ?AcademicProductFile
    {
        return $product->files()->where('is_active', true)->where('is_primary', true)->first();
    }

    private function featuredQuery(): Builder
    {
        return AcademicProduct::query()->with([
            'productType:id,name,group',
            'researchLine:id,name',
            'subjectArea:id,name',
            'authors',
            'files' => fn ($query) => $query->where('is_active', true)->where('is_primary', true)->with('uploadedBy:id,name'),
        ]);
    }

    private function publicQuery(): Builder
    {
        return AcademicProduct::query()->with([
            'productType:id,name,group',
            'researchLine:id,name',
            'subjectArea:id,name',
            'authors',
            'files' => fn ($query) => $query->where('is_active', true)->where('is_primary', true),
        ]);
    }

    public function taxonomyIsActive(string $taxonomy, int $id): bool
    {
        $model = CatalogTaxonomyRepository::modelFor($taxonomy);

        return $model::query()->whereKey($id)->where('is_active', true)->exists();
    }

    public function present(AcademicProduct $product): array
    {
        return [
            'id' => $product->id,
            'code' => $product->code,
            'owner_id' => $product->owner_id,
            'owner' => $product->owner?->only(['id', 'name']),
            'product_type' => $product->productType,
            'research_line' => $product->researchLine,
            'subject_area' => $product->subjectArea,
            'title' => $product->title,
            'authors' => $product->authors->map(fn (AcademicAuthor $author) => [
                'id' => $author->id,
                'name' => $author->name,
                'position' => $author->pivot->position,
            ])->values(),
            'career_unit' => $product->career_unit,
            'production_year' => $product->production_year,
            'summary' => $product->summary,
            'keywords' => $product->keywords,
            'status' => $product->status,
            'submitted_at' => $product->submitted_at,
            'approved_at' => $product->approved_at,
            'published_at' => $product->published_at,
            'active_files_count' => (int) ($product->active_files_count ?? 0),
            'created_at' => $product->created_at,
            'updated_at' => $product->updated_at,
        ];
    }

    public function presentPublic(AcademicProduct $product): array
    {
        /** @var AcademicProductFile|null $primaryFile */
        $primaryFile = $product->files->first();

        return [
            'code' => $product->code,
            'product_type' => $product->productType,
            'research_line' => $product->researchLine,
            'subject_area' => $product->subjectArea,
            'title' => $product->title,
            'authors' => $product->authors->pluck('name')->values(),
            'career_unit' => $product->career_unit,
            'production_year' => $product->production_year,
            'summary' => $product->summary,
            'keywords' => $product->keywords,
            'published_at' => $product->published_at,
            'file' => $primaryFile ? [
                'name' => $primaryFile->original_name,
                'mime_type' => $primaryFile->mime_type,
                'size_bytes' => $primaryFile->size_bytes,
                'download_url' => '/api/portal/products/'.$product->code.'/file',
            ] : null,
        ];
    }

    private function replaceAuthors(AcademicProduct $product, array $authorNames): void
    {
        $oldAuthorIds = $product->authors()->pluck('academic_authors.id');
        $product->authors()->detach();

        foreach (array_values($authorNames) as $position => $name) {
            $author = AcademicAuthor::query()->create(['name' => trim($name)]);
            $product->authors()->attach($author->id, ['position' => $position + 1]);
        }

        AcademicAuthor::query()->whereIn('id', $oldAuthorIds)->whereDoesntHave('products')->delete();
    }

    private function findWithRelations(int $id): AcademicProduct
    {
        return $this->queryWithRelations()->findOrFail($id);
    }

    private function queryWithRelations(): Builder
    {
        return AcademicProduct::query()
            ->withCount(['files as active_files_count' => fn (Builder $query) => $query->where('is_active', true)])
            ->with([
                'owner:id,name',
                'productType:id,name,group,is_active',
                'researchLine:id,name,is_active',
                'subjectArea:id,name,is_active',
                'authors',
            ]);
    }
}
