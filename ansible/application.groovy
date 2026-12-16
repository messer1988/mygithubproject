pipeline {
    agent any

    /********************************************************************
     * 🌍 GLOBAL ENV
     ********************************************************************/
    environment {
        ANSIBLE_PATH = 'ansible'
        INVENTORY    = 'inventory/hosts.yaml'
        PLAYBOOK     = 'playbooks/playbook.yaml'
        credentialsId = 'meeser_ansible'
    }

    /********************************************************************
     * 🧩 PARAMETERS
     ********************************************************************/
    parameters {
        booleanParam(
                name: 'Deploy_ansible',
                defaultValue: false,
                description: 'Сценарий установки на Linux Server'
        )
    }

    /********************************************************************
     * ⚙️ OPTIONS
     ********************************************************************/
    options {
        disableConcurrentBuilds()
        skipDefaultCheckout()
        ansiColor('xterm')
        timestamps()
    }

    stages {

        /******************************************************************
         * 📦 1) CHECKOUT SOURCE
         ******************************************************************/
        stage('Checkout') {
            steps {
                echo '\033[35m============ CHECKOUT SOURCE ===============\033[0m'

                checkout scm

                sh '''
                    pwd
                    ls -la
                    ls -R "$ANSIBLE_PATH"
                '''
            }
        }

        /******************************************************************
         * 🐧 2) DEPLOY ANSIBLE
         ******************************************************************/
        stage('Deploy_ansible') {
            when {
                expression {
                    params.Deploy_ansible == true
                }
            }

            options {
                timeout(time: 5, unit: 'MINUTES')
            }

            steps {
                echo '\033[35m============ DEPLOY ANSIBLE ===============\033[0m'

                dir("${env.ANSIBLE_PATH}") {
                    sh '''
                        set -e

                        echo "===== ANSIBLE VERSION ====="
                        ansible --version

                        echo "===== CHECK INVENTORY ====="
                        ansible-inventory -i "$INVENTORY" --graph

                        echo "===== CHECK PLAYBOOK SYNTAX ====="
                        ansible-playbook \
                            -i "$credentialsId"
                            -i "$INVENTORY" \
                            "$PLAYBOOK" \
                            --syntax-check

                        echo "===== RUN ANSIBLE PLAYBOOK ====="
                        ansible-playbook \
                            -i "$INVENTORY" \
                            "$PLAYBOOK"
                    '''
                }
            }
        }
    }

    /********************************************************************
     * 🧹 POST
     ********************************************************************/
    post {
        success {
            script {
                if (params.Deploy_ansible) {
                    echo '✅ Ansible Playbook successfully completed'
                } else {
                    echo 'ℹ️ Deploy_ansible scenario was not selected'
                }
            }
        }

        failure {
            echo '❌ Pipeline failed. Check Console Output'
        }

        always {
            echo '============ PIPELINE FINISHED ==============='
        }
    }
}