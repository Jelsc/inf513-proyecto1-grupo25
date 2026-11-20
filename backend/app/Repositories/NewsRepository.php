<?php

namespace App\Repositories;

use App\Models\News;
use Illuminate\Database\Eloquent\Builder;
use Illuminate\Database\Eloquent\Collection;

class NewsRepository
{
    public function listForAdministration(): Collection
    {
        return News::query()->orderByDesc('updated_at')->get();
    }

    public function listPublished(?string $search = null): Collection
    {
        return $this->publishedQuery($search)
            ->orderByDesc('published_at')
            ->orderByDesc('id')
            ->get(['id', 'title', 'slug', 'summary', 'status', 'published_at', 'updated_at']);
    }

    public function findPublishedBySlug(string $slug): ?News
    {
        return News::query()->where('status', 'published')->where('slug', $slug)->first();
    }

    public function create(array $attributes): News
    {
        return News::query()->create($attributes)->refresh();
    }

    public function update(News $news, array $attributes): News
    {
        $news->update($attributes);

        return $news->refresh();
    }

    public function publish(News $news): News
    {
        $news->update(['status' => 'published', 'published_at' => now()]);

        return $news->refresh();
    }

    public function slugExists(string $slug, ?int $ignoreId = null): bool
    {
        return News::query()
            ->where('slug', $slug)
            ->when($ignoreId !== null, fn (Builder $query) => $query->whereKeyNot($ignoreId))
            ->exists();
    }

    private function publishedQuery(?string $search = null): Builder
    {
        return News::query()
            ->where('status', 'published')
            ->when($search !== null && trim($search) !== '', function (Builder $query) use ($search): void {
                $term = '%'.mb_strtolower(trim($search)).'%';
                $query->where(function (Builder $matches) use ($term): void {
                    $matches->whereRaw('LOWER(title) LIKE ?', [$term])
                        ->orWhereRaw('LOWER(summary) LIKE ?', [$term])
                        ->orWhereRaw('LOWER(body) LIKE ?', [$term]);
                });
            });
    }
}
