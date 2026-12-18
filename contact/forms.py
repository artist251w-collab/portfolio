from django import forms

from .models import ContactMessage

BOOTSTRAP_INPUT = {"class": "form-control form-control-lg"}
BOOTSTRAP_TEXTAREA = {"class": "form-control", "rows": 5}


class ContactForm(forms.ModelForm):
    class Meta:
        model = ContactMessage
        fields = ["name", "email", "subject", "message"]
        widgets = {
            "name": forms.TextInput(attrs={**BOOTSTRAP_INPUT, "placeholder": "Your name"}),
            "email": forms.EmailInput(attrs={**BOOTSTRAP_INPUT, "placeholder": "you@example.com"}),
            "subject": forms.TextInput(attrs={**BOOTSTRAP_INPUT, "placeholder": "What is this about?"}),
            "message": forms.Textarea(attrs={**BOOTSTRAP_TEXTAREA, "placeholder": "Write your message here..."}),
        }
        labels = {
            "name": "Full name",
            "email": "Email address",
            "subject": "Subject",
            "message": "Message",
        }
