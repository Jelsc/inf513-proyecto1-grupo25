<?php

namespace App\Services;

use App\Models\AcademicProduct;
use App\Models\User;
use App\Repositories\AcademicProductWorkflowRepository;
use Illuminate\Contracts\Pagination\LengthAwarePaginator;

class AcademicProductEditorialService
{
    public function __construct(
        private readonly AcademicProductWorkflowRepository $workflow,
        private readonly AcademicProductService $products,
    ) {}

    public function submit(User $user, AcademicProduct $product): AcademicProduct
    {
        $this->assertOwnerOrAdministrator($user, $product);

        return $this->workflow->transition($product, $user, 'draft', 'in_review', ['submitted_at' => now()]);
    }

    public function revise(User $user, AcademicProduct $product): AcademicProduct
    {
        $this->assertOwnerOrAdministrator($user, $product);
        abort_unless(in_array($product->status, ['observed', 'rejected'], true), 409, 'Solo un producto observado o rechazado puede volver a borrador.');

        return $this->workflow->transition($product, $user, $product->status, 'draft', [
            'submitted_at' => null,
            'approved_at' => null,
            'published_at' => null,
        ]);
    }

    public function observe(User $administrator, AcademicProduct $product, string $note): AcademicProduct
    {
        $this->assertAdministrator($administrator);

        return $this->workflow->transition($product, $administrator, 'in_review', 'observed', note: trim($note));
    }

    public function reject(User $administrator, AcademicProduct $product, string $note): AcademicProduct
    {
        $this->assertAdministrator($administrator);

        return $this->workflow->transition($product, $administrator, 'in_review', 'rejected', note: trim($note));
    }

    public function approve(User $administrator, AcademicProduct $product, ?string $note = null): AcademicProduct
    {
        $this->assertAdministrator($administrator);

        return $this->workflow->transition(
            $product,
            $administrator,
            'in_review',
            'approved',
            ['approved_at' => now()],
            $note,
            requirePrimaryFile: true,
        );
    }

    public function publish(User $administrator, AcademicProduct $product): AcademicProduct
    {
        $this->assertAdministrator($administrator);

        return $this->workflow->transition(
            $product,
            $administrator,
            'approved',
            'published',
            ['published_at' => now()],
            requirePrimaryFile: true,
        );
    }

    public function reviewQueue(int $perPage): LengthAwarePaginator
    {
        return $this->workflow->reviewQueue(min(max($perPage, 1), 50));
    }

    public function history(User $user, AcademicProduct $product): array
    {
        $this->assertOwnerOrAdministrator($user, $product);

        return $this->workflow->history($product)->map(fn ($event) => [
            'id' => $event->id,
            'actor' => $event->actor?->only(['id', 'name', 'role']),
            'from_status' => $event->from_status,
            'to_status' => $event->to_status,
            'note' => $event->note,
            'created_at' => $event->created_at,
        ])->all();
    }

    public function present(AcademicProduct $product): array
    {
        return $this->products->present($product);
    }

    private function assertOwnerOrAdministrator(User $user, AcademicProduct $product): void
    {
        abort_unless($user->isAdministrator() || $product->owner_id === $user->id, 403, 'Solo quien registró este producto o una persona administradora puede realizar esta acción.');
    }

    private function assertAdministrator(User $user): void
    {
        abort_unless($user->is_active && $user->isAdministrator(), 403, 'Solo una persona administradora puede revisar o publicar productos.');
    }
}
