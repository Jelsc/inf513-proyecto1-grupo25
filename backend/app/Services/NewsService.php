<?php

namespace App\Services;

use App\Models\News;
use App\Repositories\NewsRepository;
use Illuminate\Database\Eloquent\Collection;
use Illuminate\Support\Str;

class NewsService
{
    public function __construct(private readonly NewsRepository $news) {}

    public function listForAdministration(): Collection
    {
        return $this->news->listForAdministration();
    }

    public function listPublished(?string $search = null): Collection
    {
        return $this->news->listPublished($search);
    }

    public function publishedBySlug(string $slug): ?News
    {
        return $this->news->findPublishedBySlug($slug);
    }

    public function create(array $attributes): News
    {
        $attributes['slug'] = $this->uniqueSlug($attributes['title']);

        return $this->news->create($attributes);
    }

    public function update(News $news, array $attributes): News
    {
        if (array_key_exists('title', $attributes)) {
            $attributes['slug'] = $this->uniqueSlug($attributes['title'], $news->id);
        }

        return $this->news->update($news, $attributes);
    }

    public function publish(News $news): News
    {
        if ($news->status === 'published') {
            return $news;
        }

        return $this->news->publish($news);
    }

    private function uniqueSlug(string $title, ?int $ignoreId = null): string
    {
        $base = Str::slug($title) ?: 'noticia';
        $slug = $base;
        $suffix = 2;

        while ($this->news->slugExists($slug, $ignoreId)) {
            $slug = $base.'-'.$suffix++;
        }

        return $slug;
    }
}
