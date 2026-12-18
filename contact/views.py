"""Contact page — the form saves messages to the database."""
from django.contrib import messages
from django.urls import reverse_lazy
from django.views.generic import CreateView

from core.context_processors import SITE

from .forms import ContactForm
from .models import ContactMessage


class ContactCreateView(CreateView):
    model = ContactMessage
    form_class = ContactForm
    template_name = "contact/contact.html"
    success_url = reverse_lazy("contact:contact")

    def get_context_data(self, **kwargs):
        context = super().get_context_data(**kwargs)
        context.update(
            {
                "site": SITE,
                "page_title": "Contact Us",
            }
        )
        return context

    def form_valid(self, form):
        messages.success(
            self.request,
            "Thanks for reaching out! Your message has been saved — "
            "our team will get back to you soon. 🎉",
        )
        return super().form_valid(form)

    def form_invalid(self, form):
        messages.error(
            self.request,
            "Oops — please correct the errors highlighted below and try again.",
        )
        return super().form_invalid(form)


contact_view = ContactCreateView.as_view()
