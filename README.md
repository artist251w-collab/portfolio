# Society of Computer Science — Website

A complete, production-ready **Django 5** website for the *Society of Computer
Science* brand, with a sky-blue theme, Bootstrap 5, and one Django app per
section.

![Python](https://img.shields.io/badge/Python-3.10%2B-38BDF8)
![Django](https://img.shields.io/badge/Django-5.x-0369A1)
![Bootstrap](https://img.shields.io/badge/Bootstrap-5.3-F0F9FF)

---

## ✨ Features

| Page | Route | Description |
|------|-------|-------------|
| Home | `/` | Hero + tagline, about snippet, stats, upcoming events, latest posts, "Join Us" CTA |
| About | `/about/` | Mission, vision, history timeline, values |
| Events | `/events/` | Upcoming & past events with date, venue, description (+ detail pages) |
| Team | `/team/` | Members with photo, name, role, bio and social links |
| Blog / News | `/blog/` | List + detail pages for articles |
| Contact | `/contact/` | Form that **saves messages to the database** (viewable in admin) |
| Admin | `/admin/` | Fully registered models, branded headers |

**Design:** primary `#38BDF8`, dark accent `#0369A1`, light background
`#F0F9FF`, white cards — clean, modern, mobile-first, responsive.

---

## 📁 Project structure

```
portfolio/
├── manage.py                     # Django CLI entry point
├── requirements.txt              # Django 5
├── README.md
├── scripts/
│   └── setup.sh                  # One-shot venv + migrate + seed + superuser
│
├── config/                       # Project package
│   ├── settings.py               # SQLite, static/media, apps, sky theme tags
│   ├── urls.py                   # Root URLs + branded admin
│   ├── wsgi.py / asgi.py
│
├── core/                         # App: Home, About, shared context
│   ├── views.py                  # home(), about(), 404/500
│   ├── urls.py
│   ├── context_processors.py     # SITE brand/nav/footer data
│   └── management/commands/seed_demo.py
│
├── events/                       # App: events
│   ├── models.py                 # Event (title, date, venue, description, image…)
│   ├── admin.py / views.py / urls.py
│
├── team/                         # App: team members
│   ├── models.py                 # Member (photo, name, role, bio, socials…)
│   ├── admin.py / views.py / urls.py
│
├── blog/                         # App: blog / news
│   ├── models.py                 # Post (title, author, excerpt, content, image…)
│   ├── admin.py / views.py / urls.py
│
├── contact/                      # App: contact form
│   ├── models.py                 # ContactMessage (saved to DB)
│   ├── forms.py                  # ModelForm with Bootstrap widgets
│   ├── admin.py / views.py / urls.py
│
├── templates/                    # Project-level templates (inherit base.html)
│   ├── base.html                 # <!DOCTYPE>, navbar, messages, footer, scripts
│   ├── includes/
│   │   ├── navbar.html           # Brand + logo + nav + "Join Us" button
│   │   ├── footer.html           # Social links + contact info
│   │   └── event_card.html       # Reusable event card
│   ├── core/      home.html · about.html · 404.html · 500.html
│   ├── events/    event_list.html · event_detail.html
│   ├── team/      team_list.html
│   ├── blog/      post_list.html · post_detail.html
│   └── contact/   contact.html
│
├── static/                       # Static files (STATICFILES_DIRS)
│   ├── css/style.css             # Sky-blue theme + component styles
│   ├── js/main.js                # Navbar shadow, reveal animations, alerts
│   ├── images/logo.svg           # Logo placeholder
│   └── vendor/                   # bootstrap.min.css + bootstrap.bundle.min.js
│
├── media/                        # Uploaded images (demo seed content)
│   ├── team/ · events/ · blog/
│
└── db.sqlite3                    # Created by migrate (git-ignored)
```

---

## 🚀 Setup

### Option A — one-shot script

```bash
cd portfolio
chmod +x scripts/setup.sh
./scripts/setup.sh
source .venv/bin/activate
python manage.py runserver
```

### Option B — step by step

```bash
# 1. Virtual environment
python3 -m venv .venv
source .venv/bin/activate          # Windows: .venv\Scripts\activate

# 2. Install dependencies
pip install -r requirements.txt    # Django 5.x

# 3. Migrate the SQLite database
python manage.py migrate

# 4. (Optional) load demo events / team / blog posts / sample message
python manage.py seed_demo

# 5. Create the admin superuser
python manage.py createsuperuser
#    — or non-interactively:
#    DJANGO_SUPERUSER_USERNAME=admin \
#    DJANGO_SUPERUSER_PASSWORD=change-me \
#    DJANGO_SUPERUSER_EMAIL=admin@example.edu \
#    python manage.py createsuperuser --noinput

# 6. Run the development server
python manage.py runserver
```

Then open:

* **Site** → <http://127.0.0.1:8000/>
* **Admin** → <http://127.0.0.1:8000/admin/> (superuser credentials from step 5)

---

## 🛠 Useful commands

```bash
python manage.py makemigrations   # create migrations after model changes
python manage.py migrate          # apply migrations
python manage.py seed_demo        # (re-)seed demo content (idempotent)
python manage.py createsuperuser  # admin account
python manage.py collectstatic    # gather static files for deployment
python manage.py shell            # interactive Django shell
python manage.py test             # run tests
```

## 🎨 Theme reference

| Token | Value |
|-------|-------|
| Primary | `#38BDF8` (sky blue) |
| Dark accent | `#0369A1` |
| Light background | `#F0F9FF` |
| Cards | `#FFFFFF` |

Customisations live in `static/css/style.css` (loaded after Bootstrap so
`.btn-primary`, links, navbar, cards, footer and forms are re-skinned to the
sky-blue palette). Brand copy, contact details and social URLs are centralised
in `core/context_processors.py` and appear site-wide via `{{ SITE.* }}`.

## 📦 Deployment notes

* Set `DJANGO_SECRET_KEY`, `DJANGO_DEBUG=0` and `DJANGO_ALLOWED_HOSTS`.
* Run `python manage.py collectstatic` and serve `staticfiles/` with your web
  server / CDN; serve `media/` for uploaded images.
* `db.sqlite3` is fine for small sites; swap `DATABASES` for PostgreSQL when
  you outgrow it.
