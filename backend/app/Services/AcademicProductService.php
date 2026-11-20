<?php

namespace App\Services;

use App\Models\AcademicProduct;
use App\Models\User;
use App\Repositories\AcademicProductRepository;
use Illuminate\Contracts\Pagination\LengthAwarePaginator;
use Illuminate\Support\Str;

class AcademicProductService
{
    public function __construct(private readonly AcademicProductRepository $products) {}

    public function paginate(User $user, array $filters): LengthAwarePaginator
    {
        $perPage = min(max((int) ($filters['per_page'] ?? 12), 1), 50);

        return $this->products->paginate($user, $user->isAdministrator(), $filters, $perPage);
    }

    public function ownFirstPage(User $user): LengthAwarePaginator
    {
        return $this->products->paginate($user, false, [], 10);
    }

    public function create(User $owner, array $attributes): AcademicProduct
    {
        $authorNames = $attributes['authors'];
        unset($attributes['authors']);
        $attributes['code'] = 'AP-'.strtoupper((string) Str::ulid());

        $this->assertActiveTaxonomies($attributes);

        return $this->products->create($attributes, $owner, $authorNames);
    }

    public function update(User $user, AcademicProduct $product, array $attributes): AcademicProduct
    {
        abort_unless($user->isAdministrator() || $product->owner_id === $user->id, 403, 'Solo quien registró este producto o una persona administradora puede modificarlo.');
        abort_unless(in_array($product->status, ['draft', 'observed'], true), 409, 'El producto no se puede editar en su estado actual.');

        $authorNames = $attributes['authors'] ?? null;
        unset($attributes['authors'], $attributes['code'], $attributes['owner_id'], $attributes['status']);
        $this->assertActiveTaxonomies($attributes, $product);

        return $this->products->update($product, $attributes, $authorNames);
    }

    public function featured(): array
    {
        return $this->products->featured();
    }

    public function searchPublished(array $filters): LengthAwarePaginator
    {
        $perPage = min(max((int) ($filters['per_page'] ?? 12), 1), 50);
        $page = min(max((int) ($filters['page'] ?? 1), 1), 1000000);

        return $this->products->paginatePublished($filters, $perPage, $page);
    }

    public function publicFilterOptions(): array
    {
        return $this->products->publicFilterOptions();
    }

    public function publicByCode(string $code): array
    {
        $product = $this->products->findPublishedByCode($code);

        abort_if($product === null, 404, 'El producto solicitado no está publicado.');

        return $this->products->presentPublic($product);
    }

    public function present(AcademicProduct $product): array
    {
        return $this->products->present($product);
    }

    private function assertActiveTaxonomies(array $attributes, ?AcademicProduct $existing = null): void
    {
        $checks = [
            'product_type_id' => 'product-types',
            'research_line_id' => 'research-lines',
            'subject_area_id' => 'subject-areas',
        ];

        foreach ($checks as $field => $taxonomy) {
            if (! array_key_exists($field, $attributes)) {
                continue;
            }

            $id = (int) $attributes[$field];
            if ($existing && (int) $existing->{$field} === $id) {
                continue;
            }

            abort_unless($this->products->taxonomyIsActive($taxonomy, $id), 422, 'Elegí una clasificación activa para el producto.');
        }
    }
}
