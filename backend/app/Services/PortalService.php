<?php

namespace App\Services;

class PortalService
{
    public function __construct(
        private readonly NewsService $news,
        private readonly AcademicProductService $products,
    ) {}

    public function home(?string $search = null): array
    {
        return [
            'presentation' => [
                'title' => 'Repositorio académico',
                'description' => 'Espacio de consulta de la producción académica, de investigación y de extensión.',
            ],
            'news' => $this->news->listPublished($search),
            'featured_academic_content' => $this->products->featured(),
        ];
    }
}
