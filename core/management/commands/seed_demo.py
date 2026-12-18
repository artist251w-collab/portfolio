"""Seed the database with demo events, team members and blog posts.

Run:  python manage.py seed_demo
Safe to re-run — existing records (matched by slug/name) are left untouched.
"""
from datetime import datetime

from django.core.management.base import BaseCommand
from django.utils import timezone
from django.utils.text import slugify

from blog.models import Post
from contact.models import ContactMessage
from events.models import Event
from team.models import Member


def aware(year, month, day, hour=0, minute=0):
    return timezone.make_aware(datetime(year, month, day, hour, minute))


EVENTS = [
    {
        "title": "New Year Code Sprint 2027",
        "date": aware(2027, 1, 16, 10, 0),
        "venue": "Innovation Lab, Block C",
        "is_featured": True,
        "image": "events/event-code-sprint.jpg",
        "description": (
            "Kick off the year with a 12-hour beginner-friendly coding sprint! "
            "Form a team (or meet one on the spot), pick a mini-project from our "
            "list, and ship something real before dinner. Laptops, mentors and "
            "plenty of pizza provided. Absolute beginners are especially welcome — "
            "we'll help you set up your environment from scratch."
        ),
    },
    {
        "title": "Web Development Workshop: Zero to Deploy",
        "date": aware(2027, 2, 6, 14, 0),
        "venue": "Seminar Hall 2, Main Building",
        "is_featured": True,
        "image": "events/event-web-workshop.jpg",
        "description": (
            "A hands-on afternoon covering HTML, CSS, JavaScript and Django. "
            "By the end of the session you will have built and deployed a small "
            "website of your own. Bring a laptop; prior programming experience "
            "is helpful but not required. Certificates of participation for all."
        ),
    },
    {
        "title": "AI & Machine Learning Bootcamp",
        "date": aware(2027, 3, 14, 9, 30),
        "venue": "Computer Centre, Room 101",
        "is_featured": False,
        "image": "events/event-ai-bootcamp.jpg",
        "description": (
            "A full-day bootcamp that demystifies machine learning: from your "
            "first Jupyter notebook to training and evaluating a real model on a "
            "public dataset. Sections run in the morning, a Kaggle-style mini "
            "challenge after lunch, and demos at sunset. No GPU required — we "
            "provide cloud credits."
        ),
    },
    {
        "title": "Hacktoberfest Kickoff Party",
        "date": aware(2026, 10, 3, 16, 0),
        "venue": "Open Air Amphitheatre",
        "is_featured": False,
        "image": "events/event-hacktoberfest.jpg",
        "description": (
            "We celebrated open source with a lightning-talk evening, sticker "
            "swag and a live walkthrough of how to make your very first pull "
            "request. Members shared their favourite repositories and we "
            "brainstormed projects to contribute to throughout October."
        ),
    },
    {
        "title": "Alumni in Tech — Panel Discussion",
        "date": aware(2026, 11, 21, 17, 0),
        "venue": "Main Auditorium",
        "is_featured": False,
        "image": "events/event-alumni-panel.jpg",
        "description": (
            "Five alumni working at startups and product companies answered "
            "honest questions about internships, interviews and life after "
            "graduation. Highlights: how they prepared for placements, what "
            "they wish they had built sooner, and the value of side projects."
        ),
    },
]

TEAM = [
    {
        "name": "Ananya Sharma",
        "role": "President",
        "order": 1,
        "photo": "team/ananya-sharma.jpg",
        "email": "ananya@example.edu",
        "github_url": "https://github.com/",
        "linkedin_url": "https://www.linkedin.com/",
        "bio": "Final-year CS student who believes every idea deserves a prototype. Leads society strategy and still codes on weekends.",
    },
    {
        "name": "Rohan Mehta",
        "role": "Technical Head",
        "order": 2,
        "photo": "team/rohan-mehta.jpg",
        "email": "rohan@example.edu",
        "github_url": "https://github.com/",
        "linkedin_url": "https://www.linkedin.com/",
        "bio": "Full-stack developer and workshop fanatic. Runs our weekly code reviews and maintains the society's open-source tools.",
    },
    {
        "name": "Fatima Khan",
        "role": "Events Head",
        "order": 3,
        "photo": "team/fatima-khan.jpg",
        "email": "fatima@example.edu",
        "linkedin_url": "https://www.linkedin.com/",
        "bio": "Logistics wizard who somehow makes 200-person hackathons run on time. Loves good agendas and better chai.",
    },
    {
        "name": "Dev Patel",
        "role": "Design Head",
        "order": 4,
        "photo": "team/dev-patel.jpg",
        "email": "dev@example.edu",
        "github_url": "https://github.com/",
        "linkedin_url": "https://www.linkedin.com/",
        "bio": "Designs our posters, decks and this very website. Figma by day, CSS by night, pixel-perfect always.",
    },
]

POSTS = [
    {
        "title": "Hacktoberfest 2026: 40+ Merged Pull Requests Later",
        "author": "Rohan Mehta",
        "published_at": aware(2026, 10, 28, 18, 0),
        "image": "blog/post-hacktoberfest.jpg",
        "excerpt": "Our members contributed to 12 open-source repositories this October — here's what we learned about reading foreign codebases.",
        "content": (
            "This October, 34 members of the Society of Computer Science took part "
            "in Hacktoberfest and together merged more than 40 pull requests.\n\n"
            "The highlight was the kickoff session, where first-time contributors "
            "learned how to read an unfamiliar repository, run it locally, find a "
            "good first issue, and write a PR description a maintainer would "
            "actually enjoy reviewing.\n\n"
            "Takeaways we're carrying forward:\n\n"
            "- Start small. Documentation and test fixes are real contributions.\n"
            "- Read CONTRIBUTING.md before writing a single line.\n"
            "- Ask questions early — maintainers are friendlier than you think.\n\n"
            "See you next October, and happy committing in the meantime!"
        ),
    },
    {
        "title": "Recap: Build Night — A Django App in Three Hours",
        "author": "Ananya Sharma",
        "published_at": aware(2026, 11, 25, 20, 0),
        "image": "blog/post-build-night.jpg",
        "excerpt": "Forty students, one long evening, and a working event-booking app by midnight. Here's how the night unfolded.",
        "content": (
            "Last Friday we ran our first Build Night of the semester: a "
            "three-hour guided session where everyone ships something real.\n\n"
            "We started with 'django-admin startproject', walked through models "
            "and templates together, then split into teams of four. By 8 PM the "
            "first 'Hello, world!' was on screen; by 9:30 we had forms saving to "
            "SQLite; and by midnight, four different event-booking apps were "
            "demoed to applause (and a few dramatic bugs).\n\n"
            "Big thanks to our mentors from the senior batch who roamed the room "
            "with laptops open, and to the cafeteria team for the emergency coffee.\n\n"
            "Build Night happens every last Friday of the month. Bring a laptop, "
            "leave with an app."
        ),
    },
    {
        "title": "New Semester, New Lineup: 5 Events You Shouldn't Miss",
        "author": "Fatima Khan",
        "published_at": aware(2026, 12, 10, 12, 0),
        "image": "blog/post-new-semester.jpg",
        "excerpt": "From a beginner code sprint to a full-day AI bootcamp — here's everything we have planned for the coming months.",
        "content": (
            "A new semester means a fresh calendar, and this one is our best yet.\n\n"
            "1. New Year Code Sprint (16 Jan) — twelve hours, mini-projects, free food.\n"
            "2. Zero to Deploy web workshop (6 Feb) — leave with a live website.\n"
            "3. Weekly Friday meetups — short talks, demos and code review.\n"
            "4. AI & Machine Learning Bootcamp (14 Mar) — notebooks to models.\n"
            "5. Build Night — our monthly ship-something-evening.\n\n"
            "Follow the blog or join the group chat so you don't miss "
            "registrations — code sprint seats are limited and fill fast.\n\n"
            "See you there!"
        ),
    },
]

MESSAGES = [
    {
        "name": "Priya Nair",
        "email": "priya@example.edu",
        "subject": "Join Us",
        "message": (
            "Hi! I'm a second-year CS student and I'd love to join the society. "
            "I've been learning Python on my own and want to work on real projects "
            "with other people. Are there any beginner-friendly sessions next week?"
        ),
    },
]


class Command(BaseCommand):
    help = "Seed demo content (events, team, blog posts, one contact message)."

    def handle(self, *args, **options):
        self.seed_events()
        self.seed_team()
        self.seed_posts()
        self.seed_messages()
        self.stdout.write(self.style.SUCCESS("✅ Demo content ready."))

    # ------------------------------------------------------------------ #
    def seed_events(self):
        for item in EVENTS:
            slug = slugify(item["title"])
            if Event.objects.filter(slug=slug).exists():
                continue
            image = item.pop("image")
            event = Event(slug=slug, **item)
            if image and (self.media_root / image).exists():
                event.image.name = image
            event.save()
            self.stdout.write(f"  • event: {event.title}")

    def seed_team(self):
        for item in TEAM:
            if Member.objects.filter(name=item["name"]).exists():
                continue
            image = item.pop("photo")
            member = Member(**item)
            if image and (self.media_root / image).exists():
                member.photo.name = image
            member.save()
            self.stdout.write(f"  • team:   {member.name}")

    def seed_posts(self):
        for item in POSTS:
            slug = slugify(item["title"])
            if Post.objects.filter(slug=slug).exists():
                continue
            image = item.pop("image")
            post = Post(slug=slug, **item)
            if image and (self.media_root / image).exists():
                post.image.name = image
            post.save()
            self.stdout.write(f"  • post:   {post.title}")

    def seed_messages(self):
        for item in MESSAGES:
            if ContactMessage.objects.filter(email=item["email"], subject=item["subject"]).exists():
                continue
            msg = ContactMessage.objects.create(**item)
            self.stdout.write(f"  • inbox:  {msg.name} — {msg.subject}")

    @property
    def media_root(self):
        from django.conf import settings

        return settings.MEDIA_ROOT
