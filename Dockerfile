FROM composer:2 AS composer
FROM php:8.4-fpm-alpine3.22

# Same official PHP base as P2; SQLite is required for isolated tests.
RUN apk add --no-cache postgresql-dev sqlite-dev \
    && docker-php-ext-install pdo_pgsql pdo_sqlite
COPY --from=composer /usr/bin/composer /usr/bin/composer
WORKDIR /var/www/html
ENV COMPOSER_ALLOW_SUPERUSER=1
COPY backend/composer.json backend/composer.lock ./
RUN composer install --no-interaction --prefer-dist --no-scripts
COPY backend/ ./
RUN mkdir -p storage/framework/cache/data storage/framework/sessions \
        storage/framework/views storage/framework/testing storage/logs bootstrap/cache \
    && composer dump-autoload --no-interaction \
    && chown -R www-data:www-data storage bootstrap/cache
EXPOSE 8000
CMD ["php", "artisan", "serve", "--host=0.0.0.0", "--port=8000"]
